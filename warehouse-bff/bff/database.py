from __future__ import annotations

from contextlib import contextmanager
import json
import sqlite3
import threading
import uuid
from datetime import date, datetime, timezone
from pathlib import Path
from typing import Any, Iterator

from .gs1 import parse_gs1
from .media import MediaStore
from .security import hash_pin, offline_pin_digest, sha256_hex, verify_pin


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def parse_iso_ts(value: str | None) -> float:
    if not value:
        return 0.0
    try:
        return datetime.strptime(value, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc).timestamp()
    except ValueError:
        return 0.0


class DomainError(Exception):
    def __init__(self, status_code: int, code: str, message: str, details: dict[str, Any] | None = None) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message
        self.details = details or {}


class WarehouseStore:
    """SQLite WAL хранилище Warehouse BFF (v2: характеристики, упаковки, серии, КИЗ, палеты, контроль оффлайн-участников)."""

    def __init__(self, db_path: Path, default_device_token: str, default_warehouse_id: str) -> None:
        self.db_path = db_path
        self.default_device_token = default_device_token
        self.default_warehouse_id = default_warehouse_id
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._lock = threading.RLock()
        self._init_schema()

    @contextmanager
    def _connect(self) -> Iterator[sqlite3.Connection]:
        conn = sqlite3.connect(str(self.db_path), timeout=30.0, check_same_thread=False)
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA journal_mode=WAL;")
        conn.execute("PRAGMA foreign_keys=ON;")
        try:
            yield conn
            conn.commit()
        except Exception:
            conn.rollback()
            raise
        finally:
            conn.close()

    def _next_cursor(self, conn: sqlite3.Connection) -> int:
        conn.execute("UPDATE sync_seq SET val = val + 1 WHERE id = 1")
        row = conn.execute("SELECT val FROM sync_seq WHERE id = 1").fetchone()
        return int(row["val"])

    def _ensure_column(self, conn: sqlite3.Connection, table: str, column: str, definition: str) -> None:
        cols = {r["name"] for r in conn.execute(f"PRAGMA table_info({table})").fetchall()}
        if column not in cols:
            conn.execute(f"ALTER TABLE {table} ADD COLUMN {column} {definition}")

    def _upgrade_product_series_policy(self, conn: sqlite3.Connection) -> None:
        # SQLite cannot alter a CHECK constraint in place.
        conn.execute("PRAGMA foreign_keys=OFF")
        try:
            conn.execute("BEGIN IMMEDIATE")
            row = conn.execute("SELECT sql FROM sqlite_master WHERE type='table' AND name='products'").fetchone()
            if row and "series_policy IN" in row["sql"] and "'REQUIRED_BATCH'" not in row["sql"]:
                schema = row["sql"].replace("'REQUIRED_BATCH_AND_EXPIRY'", "'REQUIRED_BATCH', 'REQUIRED_BATCH_AND_EXPIRY'")
                indexes = conn.execute("SELECT sql FROM sqlite_master WHERE tbl_name='products' AND type IN ('index','trigger') AND sql IS NOT NULL").fetchall()
                conn.execute("CREATE TABLE products_with_batch " + schema[schema.index("("):])
                conn.execute("INSERT INTO products_with_batch SELECT * FROM products")
                conn.execute("DROP TABLE products")
                conn.execute("ALTER TABLE products_with_batch RENAME TO products")
                for item in indexes:
                    conn.execute(item["sql"])
                if conn.execute("PRAGMA foreign_key_check").fetchone():
                    raise sqlite3.IntegrityError("Invalid product reference during series policy upgrade")
            conn.commit()
        finally:
            if conn.in_transaction:
                conn.rollback()
            conn.execute("PRAGMA foreign_keys=ON")

    def _init_schema(self) -> None:
        with self._lock, self._connect() as conn:
            self._upgrade_product_series_policy(conn)
            conn.executescript(
                """
                CREATE TABLE IF NOT EXISTS sync_seq (
                    id INTEGER PRIMARY KEY CHECK (id = 1),
                    val INTEGER NOT NULL DEFAULT 0
                );
                INSERT OR IGNORE INTO sync_seq (id, val) VALUES (1, 0);

                CREATE TABLE IF NOT EXISTS devices (
                    device_id TEXT PRIMARY KEY,
                    serial_number TEXT UNIQUE NOT NULL,
                    model TEXT NOT NULL,
                    warehouse_id TEXT NOT NULL,
                    device_token TEXT UNIQUE NOT NULL,
                    active INTEGER NOT NULL DEFAULT 1,
                    last_seen_at TEXT,
                    created_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS operators (
                    operator_id TEXT PRIMARY KEY,
                    external_1c_id TEXT UNIQUE NOT NULL,
                    display_name TEXT NOT NULL,
                    role TEXT NOT NULL CHECK (role IN ('PICKER', 'RECEIVER', 'SHIFT_LEAD', 'ADMIN')),
                    badge_code TEXT UNIQUE NOT NULL,
                    badge_sha256 TEXT UNIQUE NOT NULL,
                    pin_hash TEXT NOT NULL,
                    offline_pin_hash TEXT NOT NULL,
                    active INTEGER NOT NULL DEFAULT 1,
                    updated_cursor INTEGER NOT NULL,
                    updated_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS products (
                    sku_id TEXT PRIMARY KEY,
                    article TEXT NOT NULL,
                    name TEXT NOT NULL,
                    base_unit TEXT NOT NULL DEFAULT 'шт',
                    track_expiry INTEGER NOT NULL DEFAULT 0,
                    track_marking INTEGER NOT NULL DEFAULT 0,
                    series_policy TEXT NOT NULL DEFAULT 'NONE'
                        CHECK (series_policy IN ('NONE', 'OPTIONAL', 'REQUIRED_EXPIRY', 'REQUIRED_BATCH', 'REQUIRED_BATCH_AND_EXPIRY')),
                    image_hash TEXT,
                    deleted INTEGER NOT NULL DEFAULT 0,
                    updated_cursor INTEGER NOT NULL,
                    updated_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS product_characteristics (
                    characteristic_id TEXT PRIMARY KEY,
                    sku_id TEXT NOT NULL REFERENCES products(sku_id) ON DELETE CASCADE,
                    name TEXT NOT NULL,
                    code TEXT,
                    deleted INTEGER NOT NULL DEFAULT 0,
                    updated_cursor INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS product_packages (
                    package_id TEXT PRIMARY KEY,
                    sku_id TEXT NOT NULL REFERENCES products(sku_id) ON DELETE CASCADE,
                    name TEXT NOT NULL,
                    multiplier REAL NOT NULL DEFAULT 1.0,
                    is_default INTEGER NOT NULL DEFAULT 0,
                    deleted INTEGER NOT NULL DEFAULT 0,
                    updated_cursor INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS barcodes (
                    barcode TEXT PRIMARY KEY,
                    sku_id TEXT NOT NULL REFERENCES products(sku_id) ON DELETE CASCADE,
                    characteristic_id TEXT REFERENCES product_characteristics(characteristic_id),
                    package_id TEXT REFERENCES product_packages(package_id),
                    multiplier REAL NOT NULL DEFAULT 1.0,
                    unit_name TEXT NOT NULL DEFAULT 'шт',
                    deleted INTEGER NOT NULL DEFAULT 0,
                    updated_cursor INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS cells (
                    cell_id TEXT PRIMARY KEY,
                    warehouse_id TEXT NOT NULL,
                    code TEXT NOT NULL,
                    zone TEXT NOT NULL,
                    deleted INTEGER NOT NULL DEFAULT 0,
                    updated_cursor INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS warehouse_documents (
                    doc_id TEXT PRIMARY KEY,
                    warehouse_id TEXT NOT NULL,
                    doc_number TEXT NOT NULL,
                    doc_type TEXT NOT NULL CHECK (doc_type IN ('RECEIVING', 'SHIPPING', 'INVENTORY', 'TRANSFER')),
                    status TEXT NOT NULL CHECK (status IN ('NEW', 'IN_PROGRESS', 'COMPLETED', 'CANCELLED')),
                    counterparty_name TEXT,
                    allow_unexpected_sku INTEGER NOT NULL DEFAULT 1,
                    allow_over_receipt INTEGER NOT NULL DEFAULT 0,
                    require_cell_scan INTEGER NOT NULL DEFAULT 0,
                    blind_count INTEGER NOT NULL DEFAULT 0,
                    external_1c_ref TEXT,
                    version INTEGER NOT NULL DEFAULT 1,
                    updated_cursor INTEGER NOT NULL,
                    completed_by TEXT REFERENCES operators(operator_id),
                    completed_at TEXT,
                    comment TEXT,
                    created_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS document_participants (
                    doc_id TEXT NOT NULL REFERENCES warehouse_documents(doc_id) ON DELETE CASCADE,
                    operator_id TEXT NOT NULL REFERENCES operators(operator_id),
                    joined_at TEXT NOT NULL,
                    last_seen_at TEXT NOT NULL,
                    PRIMARY KEY (doc_id, operator_id)
                );

                CREATE TABLE IF NOT EXISTS document_lines (
                    line_id TEXT PRIMARY KEY,
                    doc_id TEXT NOT NULL REFERENCES warehouse_documents(doc_id) ON DELETE CASCADE,
                    sku_id TEXT NOT NULL REFERENCES products(sku_id),
                    characteristic_id TEXT REFERENCES product_characteristics(characteristic_id),
                    expected_cell_id TEXT,
                    route_order INTEGER NOT NULL DEFAULT 0,
                    expected_expiry_date TEXT,
                    shortage_reported INTEGER NOT NULL DEFAULT 0,
                    recount_required INTEGER NOT NULL DEFAULT 0,
                    recount_qty REAL,
                    recount_by TEXT,
                    first_counted_by TEXT,
                    planned_qty REAL NOT NULL DEFAULT 0.0,
                    actual_qty REAL NOT NULL DEFAULT 0.0,
                    conflict_state TEXT NOT NULL DEFAULT 'NONE'
                        CHECK (conflict_state IN ('NONE', 'OVER_RECEIPT', 'UNEXPECTED_SKU', 'FEFO_VIOLATION', 'CELL_SHORTAGE'))
                );

                CREATE TABLE IF NOT EXISTS scan_events (
                    event_id TEXT PRIMARY KEY,
                    doc_id TEXT NOT NULL REFERENCES warehouse_documents(doc_id),
                    operator_id TEXT NOT NULL REFERENCES operators(operator_id),
                    device_id TEXT NOT NULL,
                    sku_id TEXT,
                    characteristic_id TEXT,
                    package_id TEXT,
                    package_qty REAL,
                    raw_barcode TEXT NOT NULL,
                    gtin TEXT,
                    serial_or_cis TEXT,
                    batch_number TEXT,
                    expiry_date TEXT,
                    cell_id TEXT,
                    container_id TEXT,
                    qty_delta REAL NOT NULL,
                    source TEXT NOT NULL CHECK (source IN ('BROADCAST_INTENT', 'KEYBOARD_WEDGE', 'MANUAL_INPUT', 'CAMERA_MLKIT')),
                    processing_state TEXT NOT NULL DEFAULT 'ACCEPTED'
                        CHECK (processing_state IN (
                            'ACCEPTED',
                            'CONFLICT_OVER_RECEIPT',
                            'CONFLICT_UNEXPECTED_SKU',
                            'CONFLICT_FEFO',
                            'DUPLICATE_CIS',
                            'QUARANTINED_DOC_CLOSED'
                        )),
                    scanned_at TEXT NOT NULL,
                    received_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS cell_stock (
                    sku_id TEXT NOT NULL REFERENCES products(sku_id) ON DELETE CASCADE,
                    characteristic_id TEXT NOT NULL DEFAULT '',
                    cell_code TEXT NOT NULL,
                    batch_number TEXT NOT NULL DEFAULT '',
                    expiry_date TEXT NOT NULL DEFAULT '',
                    qty REAL NOT NULL DEFAULT 0.0,
                    updated_at TEXT NOT NULL,
                    PRIMARY KEY (sku_id, characteristic_id, cell_code, batch_number, expiry_date)
                );

                CREATE TABLE IF NOT EXISTS stock_movements (
                    movement_id TEXT PRIMARY KEY,
                    operator_id TEXT NOT NULL REFERENCES operators(operator_id),
                    sku_id TEXT NOT NULL REFERENCES products(sku_id),
                    characteristic_id TEXT,
                    from_cell TEXT NOT NULL,
                    to_cell TEXT NOT NULL,
                    qty REAL NOT NULL,
                    batch_number TEXT,
                    expiry_date TEXT,
                    created_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS onec_commits (
                    commit_id TEXT PRIMARY KEY,
                    doc_id TEXT NOT NULL,
                    doc_number TEXT NOT NULL,
                    external_1c_ref TEXT NOT NULL,
                    payload_json TEXT NOT NULL,
                    delivery_status TEXT NOT NULL DEFAULT 'LOCAL_ONLY',
                    attempts INTEGER NOT NULL DEFAULT 0,
                    last_error TEXT,
                    delivered_at TEXT,
                    committed_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS tsd_logs (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    device_id TEXT NOT NULL,
                    operator_id TEXT,
                    app_version TEXT,
                    log_text TEXT NOT NULL,
                    created_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS print_jobs (
                    job_id TEXT PRIMARY KEY,
                    operator_id TEXT,
                    label_type TEXT NOT NULL,
                    target TEXT NOT NULL,
                    copies INTEGER NOT NULL DEFAULT 1,
                    status TEXT NOT NULL,
                    zpl_text TEXT NOT NULL,
                    created_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS warehouses (
                    warehouse_id TEXT PRIMARY KEY,
                    name TEXT NOT NULL,
                    code TEXT NOT NULL,
                    active INTEGER NOT NULL DEFAULT 1,
                    created_at TEXT NOT NULL
                );
                """
            )
            conn.execute(
                """
                INSERT OR IGNORE INTO warehouses (warehouse_id, name, code, active, created_at)
                VALUES (?, ?, ?, 1, ?)
                """,
                (self.default_warehouse_id, "Основной склад", self.default_warehouse_id, utc_now_iso()),
            )
            conn.executescript(
                """
                CREATE TABLE IF NOT EXISTS free_operation_drafts (
                    draft_id TEXT PRIMARY KEY,
                    client_op_id TEXT UNIQUE NOT NULL,
                    warehouse_id TEXT NOT NULL,
                    op_type TEXT NOT NULL CHECK (op_type IN ('WRITE_OFF', 'STOCK_IN', 'MIS_SORT', 'ADHOC_COUNT')),
                    section_code TEXT NOT NULL DEFAULT '',
                    reason TEXT NOT NULL DEFAULT '',
                    comment TEXT NOT NULL DEFAULT '',
                    operator_id TEXT NOT NULL,
                    device_id TEXT NOT NULL DEFAULT '',
                    status TEXT NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'APPROVED', 'REJECTED')),
                    items_json TEXT NOT NULL,
                    created_at TEXT NOT NULL,
                    reviewed_at TEXT,
                    onec_ref TEXT
                );
                CREATE INDEX IF NOT EXISTS idx_free_ops_status ON free_operation_drafts(status, created_at);
                """
            )
            # Безопасная миграция существующих БД v1 -> v4
            self._ensure_column(conn, "products", "series_policy", "TEXT NOT NULL DEFAULT 'NONE'")
            self._ensure_column(conn, "barcodes", "characteristic_id", "TEXT")
            self._ensure_column(conn, "barcodes", "package_id", "TEXT")
            self._ensure_column(conn, "document_participants", "last_seen_at", "TEXT NOT NULL DEFAULT ''")
            self._ensure_column(conn, "document_lines", "characteristic_id", "TEXT")
            self._ensure_column(conn, "scan_events", "characteristic_id", "TEXT")
            self._ensure_column(conn, "scan_events", "line_id", "TEXT")
            conn.execute("""
                UPDATE scan_events SET line_id = (
                    SELECT l.line_id FROM document_lines l
                    WHERE l.doc_id = scan_events.doc_id AND l.sku_id = scan_events.sku_id
                      AND COALESCE(l.characteristic_id, '') = COALESCE(scan_events.characteristic_id, '')
                    ORDER BY l.rowid LIMIT 1
                ) WHERE line_id IS NULL AND processing_state NOT IN ('QUARANTINED_DOC_CLOSED', 'DUPLICATE_CIS')
            """)
            self._ensure_column(conn, "scan_events", "package_id", "TEXT")
            self._ensure_column(conn, "scan_events", "package_qty", "REAL")
            self._ensure_column(conn, "scan_events", "container_id", "TEXT")
            self._ensure_column(conn, "warehouse_documents", "require_cell_scan", "INTEGER NOT NULL DEFAULT 0")
            self._ensure_column(conn, "warehouse_documents", "blind_count", "INTEGER NOT NULL DEFAULT 0")
            self._ensure_column(conn, "warehouse_documents", "use_pallets", "INTEGER NOT NULL DEFAULT 0")
            self._ensure_column(conn, "document_lines", "route_order", "INTEGER NOT NULL DEFAULT 0")
            self._ensure_column(conn, "document_lines", "expected_expiry_date", "TEXT")
            self._ensure_column(conn, "document_lines", "planned_batch_number", "TEXT")
            self._ensure_column(conn, "document_lines", "planned_expiry_date", "TEXT")
            self._ensure_column(conn, "document_lines", "shortage_reported", "INTEGER NOT NULL DEFAULT 0")
            self._ensure_column(conn, "document_lines", "recount_required", "INTEGER NOT NULL DEFAULT 0")
            self._ensure_column(conn, "document_lines", "recount_qty", "REAL")
            self._ensure_column(conn, "document_lines", "recount_by", "TEXT")
            self._ensure_column(conn, "document_lines", "first_counted_by", "TEXT")
            self._ensure_column(conn, "onec_commits", "delivery_status", "TEXT NOT NULL DEFAULT 'LOCAL_ONLY'")
            self._ensure_column(conn, "onec_commits", "attempts", "INTEGER NOT NULL DEFAULT 0")
            self._ensure_column(conn, "onec_commits", "last_error", "TEXT")
            self._ensure_column(conn, "onec_commits", "delivered_at", "TEXT")

    def seed_if_empty(self, media_store: MediaStore) -> None:
        with self._lock, self._connect() as conn:
            dev_count = conn.execute("SELECT COUNT(*) AS c FROM devices").fetchone()["c"]
            if dev_count == 0:
                conn.execute(
                    """
                    INSERT INTO devices (device_id, serial_number, model, warehouse_id, device_token, active, created_at)
                    VALUES (?, ?, ?, ?, ?, 1, ?)
                    """,
                    (
                        "TSD-01",
                        "ZEBRA-TC26-0001",
                        "Zebra TC26 / Web Simulator",
                        self.default_warehouse_id,
                        self.default_device_token,
                        utc_now_iso(),
                    ),
                )

            op_count = conn.execute("SELECT COUNT(*) AS c FROM operators").fetchone()["c"]
            if op_count > 0:
                return

        self.create_operator(
            display_name="Иванов Иван (Старший смены)",
            role="SHIFT_LEAD",
            badge_code="EMP-00001",
            pin="1234",
            external_1c_id="1C-USER-0001",
        )
        self.create_operator(
            display_name="Петров Алексей (Кладовщик)",
            role="RECEIVER",
            badge_code="EMP-00002",
            pin="1234",
            external_1c_id="1C-USER-0002",
        )

        self.upsert_cell("CELL-A01", self.default_warehouse_id, "A-01-02-01", "RECEIVING")
        self.upsert_cell("CELL-B03", self.default_warehouse_id, "B-03-01-04", "MAIN")
        self.upsert_cell("CELL-C02", self.default_warehouse_id, "C-02-04-02", "MAIN")

        img1 = media_store.generate_placeholder_image("SKU-001", "ART-1042 BOLT M8", (37, 99, 235))
        img2 = media_store.generate_placeholder_image("SKU-002", "ART-2088 DRILL 18V", (16, 128, 86))
        img3 = media_store.generate_placeholder_image("SKU-003", "ART-3015 TAPE 48MM", (180, 83, 9))
        img7 = media_store.generate_placeholder_image("SKU-007", "ART-7001 GLUE 310ML", (124, 58, 237))

        self.upsert_product(
            sku_id="SKU-001",
            article="ART-1042",
            name="Болт М8х40 оцинкованный (уп. 100 шт)",
            base_unit="уп",
            image_hash=img1,
            characteristics=[
                {"characteristicId": "CHAR-M8-40", "name": "Оцинкованный 40мм", "code": "ZN40"},
                {"characteristicId": "CHAR-M8-60", "name": "Нержавейка A2 60мм", "code": "SS60"},
            ],
            packages=[
                {"packageId": "PKG-BOLT-1", "name": "Упаковка (×1)", "multiplier": 1.0, "isDefault": True},
                {"packageId": "PKG-BOLT-10", "name": "Коробка (×10)", "multiplier": 10.0, "isDefault": False},
            ],
            barcodes=[
                {"barcode": "4607001234567", "packageId": "PKG-BOLT-1", "multiplier": 1.0, "unitName": "уп"},
                {"barcode": "14607001234564", "packageId": "PKG-BOLT-10", "multiplier": 10.0, "unitName": "кор"},
                {
                    "barcode": "4607001234581",
                    "characteristicId": "CHAR-M8-60",
                    "packageId": "PKG-BOLT-1",
                    "multiplier": 1.0,
                    "unitName": "уп",
                },
            ],
        )
        self.upsert_product(
            sku_id="SKU-002",
            article="ART-2088",
            name="Шуруповёрт аккумуляторный 18В Li-Ion",
            base_unit="шт",
            track_marking=True,
            image_hash=img2,
            packages=[{"packageId": "PKG-DRILL-1", "name": "Штука (×1)", "multiplier": 1.0, "isDefault": True}],
            barcodes=[
                {"barcode": "4607009876543", "packageId": "PKG-DRILL-1", "multiplier": 1.0, "unitName": "шт"},
                {"barcode": "04607009876543", "packageId": "PKG-DRILL-1", "multiplier": 1.0, "unitName": "шт"},
            ],
        )
        self.upsert_product(
            sku_id="SKU-003",
            article="ART-3015",
            name="Лента упаковочная прозрачная 48мм х 66м",
            base_unit="рул",
            image_hash=img3,
            packages=[
                {"packageId": "PKG-TAPE-1", "name": "Рулон (×1)", "multiplier": 1.0, "isDefault": True},
                {"packageId": "PKG-TAPE-6", "name": "Спайка (×6)", "multiplier": 6.0, "isDefault": False},
            ],
            barcodes=[
                {"barcode": "4607005551112", "packageId": "PKG-TAPE-1", "multiplier": 1.0, "unitName": "рул"},
                {"barcode": "14607005551119", "packageId": "PKG-TAPE-6", "multiplier": 6.0, "unitName": "спайка"},
            ],
        )
        self.upsert_product(
            sku_id="SKU-007",
            article="ART-7001",
            name="Клей монтажный 310мл (учёт серий и срока годности)",
            base_unit="шт",
            track_expiry=True,
            series_policy="REQUIRED_BATCH_AND_EXPIRY",
            image_hash=img7,
            packages=[
                {"packageId": "PKG-GLUE-1", "name": "Туба (×1)", "multiplier": 1.0, "isDefault": True},
                {"packageId": "PKG-GLUE-12", "name": "Короб (×12)", "multiplier": 12.0, "isDefault": False},
            ],
            barcodes=[
                {"barcode": "4607007770001", "packageId": "PKG-GLUE-1", "multiplier": 1.0, "unitName": "шт"},
                {"barcode": "04607007770001", "packageId": "PKG-GLUE-1", "multiplier": 1.0, "unitName": "шт"},
                {"barcode": "14607007770008", "packageId": "PKG-GLUE-12", "multiplier": 12.0, "unitName": "кор"},
            ],
        )

        self.import_receiving_document(
            {
                "docId": "DOC-PR-1482",
                "docNumber": "ПР-0001482",
                "docType": "RECEIVING",
                "warehouseId": self.default_warehouse_id,
                "counterpartyName": "ООО Поставщик-Склад",
                "allowUnexpectedSku": True,
                "allowOverReceipt": False,
                "lines": [
                    {"lineId": "L-1", "skuId": "SKU-001", "expectedCellId": "A-01-02-01", "plannedQty": 20.0},
                    {"lineId": "L-2", "skuId": "SKU-002", "expectedCellId": "B-03-01-04", "plannedQty": 5.0},
                    {"lineId": "L-3", "skuId": "SKU-003", "expectedCellId": "C-02-04-02", "plannedQty": 12.0},
                    {
                        "lineId": "L-4",
                        "skuId": "SKU-007",
                        "expectedCellId": "C-02-04-02",
                        "plannedBatchNumber": "B-2026-11",
                        "plannedExpiryDate": "2027-06-01",
                        "plannedQty": 12.0,
                    },
                ],
            }
        )

        # Начальные адресные остатки по ячейкам (для Инфо-экрана Lookup, Перемещений и Отборки)
        self.adjust_cell_stock("SKU-001", "A-01-02-01", 50.0)
        self.adjust_cell_stock("SKU-002", "B-03-01-04", 15.0)
        self.adjust_cell_stock("SKU-003", "C-02-04-02", 40.0)
        self.adjust_cell_stock("SKU-007", "C-02-04-02", 24.0, batch_number="B-2026-11", expiry_date="2027-06-01")

        # Демо-задание на отгрузку (Фаза 3: маршрут ячеек + FEFO)
        self.import_receiving_document(
            {
                "docId": "DOC-SH-0315",
                "docNumber": "ОТГ-0000315",
                "docType": "SHIPPING",
                "warehouseId": self.default_warehouse_id,
                "counterpartyName": "ООО Клиент-Розница",
                "allowUnexpectedSku": False,
                "allowOverReceipt": False,
                "requireCellScan": False,
                "lines": [
                    {"lineId": "S-1", "skuId": "SKU-001", "expectedCellId": "A-01-02-01", "routeOrder": 1, "plannedQty": 10.0},
                    {"lineId": "S-2", "skuId": "SKU-002", "expectedCellId": "B-03-01-04", "routeOrder": 2, "plannedQty": 2.0},
                    {
                        "lineId": "S-3",
                        "skuId": "SKU-007",
                        "expectedCellId": "C-02-04-02",
                        "routeOrder": 3,
                        "expectedExpiryDate": "2027-06-01",
                        "plannedQty": 6.0,
                    },
                ],
            }
        )

        # Демо-документ слепой инвентаризации (Фаза 4: blindCount + two-person recount)
        self.import_receiving_document(
            {
                "docId": "DOC-INV-0042",
                "docNumber": "ИНВ-0000042",
                "docType": "INVENTORY",
                "warehouseId": self.default_warehouse_id,
                "counterpartyName": "Инвентаризация зоны A/C",
                "allowUnexpectedSku": True,
                "allowOverReceipt": True,
                "blindCount": True,
                "lines": [
                    {"lineId": "I-1", "skuId": "SKU-001", "expectedCellId": "A-01-02-01", "routeOrder": 1, "plannedQty": 20.0},
                    {"lineId": "I-2", "skuId": "SKU-003", "expectedCellId": "C-02-04-02", "routeOrder": 2, "plannedQty": 12.0},
                ],
            }
        )

    # --- Devices ---

    def verify_device_token(self, token: str | None) -> dict[str, Any] | None:
        if not token:
            return None
        with self._lock, self._connect() as conn:
            row = conn.execute(
                "SELECT * FROM devices WHERE device_token = ? AND active = 1",
                (token.strip(),),
            ).fetchone()
            if not row:
                return None
            conn.execute("UPDATE devices SET last_seen_at = ? WHERE device_id = ?", (utc_now_iso(), row["device_id"]))
            return dict(row)

    def register_device(
        self,
        serial_number: str,
        model: str,
        warehouse_id: str | None = None,
        device_id: str | None = None,
        device_token: str | None = None,
    ) -> dict[str, Any]:
        dev_id = (device_id or f"TSD-{uuid.uuid4().hex[:6].upper()}").strip()
        token = (device_token or f"TSD-TOK-{uuid.uuid4().hex[:16].upper()}").strip()
        wh = (warehouse_id or self.default_warehouse_id).strip()
        with self._lock, self._connect() as conn:
            try:
                conn.execute(
                    """
                    INSERT INTO devices (device_id, serial_number, model, warehouse_id, device_token, active, created_at)
                    VALUES (?, ?, ?, ?, ?, 1, ?)
                    """,
                    (dev_id, serial_number.strip(), model.strip(), wh, token, utc_now_iso()),
                )
            except sqlite3.IntegrityError as exc:
                raise DomainError(409, "DEVICE_EXISTS", f"Устройство уже зарегистрировано: {exc}") from exc
            row = conn.execute("SELECT * FROM devices WHERE device_id = ?", (dev_id,)).fetchone()
            return dict(row)

    def list_devices(self) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            rows = conn.execute("SELECT * FROM devices ORDER BY created_at DESC").fetchall()
            return [dict(r) for r in rows]

    # --- Operators (Users) ---

    def create_operator(
        self,
        display_name: str,
        role: str,
        badge_code: str,
        pin: str,
        external_1c_id: str | None = None,
        operator_id: str | None = None,
    ) -> dict[str, Any]:
        name = display_name.strip()
        badge = badge_code.strip()
        pin_clean = pin.strip()
        role_upper = role.strip().upper()
        if not name:
            raise DomainError(400, "INVALID_NAME", "Укажите ФИО оператора")
        if not badge:
            raise DomainError(400, "INVALID_BADGE", "Укажите код бейджа")
        if len(pin_clean) < 4 or len(pin_clean) > 8 or not pin_clean.isdigit():
            raise DomainError(400, "INVALID_PIN", "PIN должен состоять из 4–8 цифр")
        if role_upper not in ("PICKER", "RECEIVER", "SHIFT_LEAD", "ADMIN"):
            raise DomainError(400, "INVALID_ROLE", f"Недопустимая роль: {role}")

        op_id = (operator_id or f"OP-{uuid.uuid4().hex[:8].upper()}").strip()
        ext_id = (external_1c_id or f"1C-{op_id}").strip()
        badge_hash = sha256_hex(badge)
        pin_hash = hash_pin(pin_clean)
        off_hash = offline_pin_digest(badge, pin_clean)

        with self._lock, self._connect() as conn:
            cursor = self._next_cursor(conn)
            try:
                conn.execute(
                    """
                    INSERT INTO operators
                    (operator_id, external_1c_id, display_name, role, badge_code, badge_sha256,
                     pin_hash, offline_pin_hash, active, updated_cursor, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?)
                    """,
                    (op_id, ext_id, name, role_upper, badge, badge_hash, pin_hash, off_hash, cursor, utc_now_iso()),
                )
            except sqlite3.IntegrityError as exc:
                raise DomainError(
                    409,
                    "OPERATOR_EXISTS",
                    "Оператор с таким кодом бейджа или ID 1С уже существует",
                ) from exc
            return self._operator_admin_dict(
                conn.execute("SELECT * FROM operators WHERE operator_id = ?", (op_id,)).fetchone()
            )

    def upsert_operator_from_1c(
        self,
        external_1c_id: str,
        display_name: str,
        role: str = "RECEIVER",
        badge_code: str | None = None,
        pin: str = "1234",
        active: bool = True,
    ) -> dict[str, Any]:
        ext_id = external_1c_id.strip()
        name = display_name.strip() or ext_id
        role_upper = role.strip().upper()
        if role_upper not in ("PICKER", "RECEIVER", "SHIFT_LEAD", "ADMIN"):
            role_upper = "RECEIVER"
        badge = (badge_code or ext_id).strip()
        pin_clean = pin.strip() if pin and pin.strip().isdigit() and 4 <= len(pin.strip()) <= 8 else "1234"
        badge_hash = sha256_hex(badge)
        pin_hash = hash_pin(pin_clean)
        off_hash = offline_pin_digest(badge, pin_clean)

        with self._lock, self._connect() as conn:
            cursor = self._next_cursor(conn)
            now = utc_now_iso()
            existing = conn.execute(
                "SELECT operator_id FROM operators WHERE external_1c_id = ? OR badge_code = ?",
                (ext_id, badge),
            ).fetchone()
            if existing:
                op_id = existing["operator_id"]
                conn.execute(
                    """
                    UPDATE operators
                    SET display_name = ?, role = ?, badge_code = ?, badge_sha256 = ?,
                        pin_hash = ?, offline_pin_hash = ?, active = ?, updated_cursor = ?, updated_at = ?
                    WHERE operator_id = ?
                    """,
                    (name, role_upper, badge, badge_hash, pin_hash, off_hash, int(active), cursor, now, op_id),
                )
            else:
                op_id = f"OP-{uuid.uuid4().hex[:8].upper()}"
                conn.execute(
                    """
                    INSERT INTO operators
                    (operator_id, external_1c_id, display_name, role, badge_code, badge_sha256,
                     pin_hash, offline_pin_hash, active, updated_cursor, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (op_id, ext_id, name, role_upper, badge, badge_hash, pin_hash, off_hash, int(active), cursor, now),
                )
            return self._operator_admin_dict(
                conn.execute("SELECT * FROM operators WHERE operator_id = ?", (op_id,)).fetchone()
            )

    def update_operator(self, operator_id: str, patch: dict[str, Any]) -> dict[str, Any]:
        with self._lock, self._connect() as conn:
            row = conn.execute("SELECT * FROM operators WHERE operator_id = ?", (operator_id,)).fetchone()
            if not row:
                raise DomainError(404, "OPERATOR_NOT_FOUND", "Оператор не найден")

            display_name = str(patch.get("displayName", row["display_name"])).strip()
            role = str(patch.get("role", row["role"])).strip().upper()
            active = int(bool(patch["active"])) if "active" in patch else int(row["active"])
            badge_code = row["badge_code"]
            pin_hash = row["pin_hash"]
            off_hash = row["offline_pin_hash"]

            if "pin" in patch and patch["pin"]:
                new_pin = str(patch["pin"]).strip()
                if len(new_pin) < 4 or len(new_pin) > 8 or not new_pin.isdigit():
                    raise DomainError(400, "INVALID_PIN", "PIN должен состоять из 4–8 цифр")
                pin_hash = hash_pin(new_pin)
                off_hash = offline_pin_digest(badge_code, new_pin)

            cursor = self._next_cursor(conn)
            conn.execute(
                """
                UPDATE operators
                SET display_name = ?, role = ?, active = ?, pin_hash = ?, offline_pin_hash = ?,
                    updated_cursor = ?, updated_at = ?
                WHERE operator_id = ?
                """,
                (display_name, role, active, pin_hash, off_hash, cursor, utc_now_iso(), operator_id),
            )
            updated = conn.execute("SELECT * FROM operators WHERE operator_id = ?", (operator_id,)).fetchone()
            return self._operator_admin_dict(updated)

    def list_operators(self) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            rows = conn.execute("SELECT * FROM operators ORDER BY updated_at DESC").fetchall()
            return [self._operator_admin_dict(r) for r in rows]

    def authenticate_operator(self, badge_code: str, pin: str) -> dict[str, Any]:
        badge_hash = sha256_hex(badge_code)
        with self._lock, self._connect() as conn:
            row = conn.execute("SELECT * FROM operators WHERE badge_sha256 = ?", (badge_hash,)).fetchone()
            if not row or not bool(row["active"]):
                raise DomainError(401, "AUTH_FAILED", "Неверный бейдж или пользователь заблокирован")
            if not verify_pin(pin.strip(), row["pin_hash"]):
                raise DomainError(401, "AUTH_FAILED", "Неверный PIN-код")
            return {
                "operatorId": row["operator_id"],
                "external1cId": row["external_1c_id"],
                "displayName": row["display_name"],
                "role": row["role"],
            }

    def get_operator_by_id(self, operator_id: str) -> dict[str, Any] | None:
        with self._lock, self._connect() as conn:
            row = conn.execute("SELECT * FROM operators WHERE operator_id = ? AND active = 1", (operator_id,)).fetchone()
            if not row:
                return None
            return {
                "operatorId": row["operator_id"],
                "external1cId": row["external_1c_id"],
                "displayName": row["display_name"],
                "role": row["role"],
            }

    def _operator_admin_dict(self, row: sqlite3.Row) -> dict[str, Any]:
        return {
            "operatorId": row["operator_id"],
            "external1cId": row["external_1c_id"],
            "displayName": row["display_name"],
            "role": row["role"],
            "badgeCode": row["badge_code"],
            "active": bool(row["active"]),
            "updatedAt": row["updated_at"],
        }

    # --- Catalog, Characteristics, Packages & Cells ---

    def upsert_cell(self, cell_id: str, warehouse_id: str, code: str, zone: str = "MAIN") -> dict[str, Any]:
        with self._lock, self._connect() as conn:
            cursor = self._next_cursor(conn)
            conn.execute(
                """
                INSERT INTO cells (cell_id, warehouse_id, code, zone, deleted, updated_cursor)
                VALUES (?, ?, ?, ?, 0, ?)
                ON CONFLICT(cell_id) DO UPDATE SET
                    warehouse_id = excluded.warehouse_id,
                    code = excluded.code,
                    zone = excluded.zone,
                    deleted = 0,
                    updated_cursor = excluded.updated_cursor
                """,
                (cell_id.strip(), warehouse_id.strip(), code.strip(), zone.strip(), cursor),
            )
            return {"cellId": cell_id, "warehouseId": warehouse_id, "code": code, "zone": zone}

    def upsert_product(
        self,
        sku_id: str,
        article: str,
        name: str,
        base_unit: str = "шт",
        track_expiry: bool = False,
        track_marking: bool = False,
        series_policy: str = "NONE",
        image_hash: str | None = None,
        characteristics: list[dict[str, Any]] | None = None,
        packages: list[dict[str, Any]] | None = None,
        barcodes: list[dict[str, Any]] | None = None,
    ) -> dict[str, Any]:
        sku = sku_id.strip()
        if not sku or not name.strip():
            raise DomainError(400, "INVALID_PRODUCT", "Укажите skuId и наименование товара")
        policy = series_policy.strip().upper() or "NONE"
        if policy not in ("NONE", "OPTIONAL", "REQUIRED_EXPIRY", "REQUIRED_BATCH", "REQUIRED_BATCH_AND_EXPIRY"):
            raise DomainError(400, "INVALID_SERIES_POLICY", f"Недопустимая политика серий: {series_policy}")

        with self._lock, self._connect() as conn:
            existing = conn.execute("SELECT image_hash FROM products WHERE sku_id = ?", (sku,)).fetchone()
            final_img_hash = image_hash if image_hash is not None else (existing["image_hash"] if existing else None)
            cursor = self._next_cursor(conn)
            conn.execute(
                """
                INSERT INTO products
                (sku_id, article, name, base_unit, track_expiry, track_marking, series_policy,
                 image_hash, deleted, updated_cursor, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)
                ON CONFLICT(sku_id) DO UPDATE SET
                    article = excluded.article,
                    name = excluded.name,
                    base_unit = excluded.base_unit,
                    track_expiry = excluded.track_expiry,
                    track_marking = excluded.track_marking,
                    series_policy = excluded.series_policy,
                    image_hash = excluded.image_hash,
                    deleted = 0,
                    updated_cursor = excluded.updated_cursor,
                    updated_at = excluded.updated_at
                """,
                (
                    sku,
                    article.strip() or sku,
                    name.strip(),
                    base_unit.strip() or "шт",
                    int(track_expiry or policy in ("REQUIRED_EXPIRY", "REQUIRED_BATCH_AND_EXPIRY")),
                    int(track_marking),
                    policy,
                    final_img_hash,
                    cursor,
                    utc_now_iso(),
                ),
            )

            for ch in characteristics or []:
                ch_id = str(ch.get("characteristicId") or f"CH-{uuid.uuid4().hex[:6].upper()}").strip()
                ch_name = str(ch.get("name") or "").strip()
                if not ch_name:
                    continue
                ch_cursor = self._next_cursor(conn)
                conn.execute(
                    """
                    INSERT INTO product_characteristics (characteristic_id, sku_id, name, code, deleted, updated_cursor)
                    VALUES (?, ?, ?, ?, 0, ?)
                    ON CONFLICT(characteristic_id) DO UPDATE SET
                        name = excluded.name,
                        code = excluded.code,
                        deleted = 0,
                        updated_cursor = excluded.updated_cursor
                    """,
                    (ch_id, sku, ch_name, ch.get("code"), ch_cursor),
                )

            for pkg in packages or []:
                pkg_id = str(pkg.get("packageId") or f"PKG-{uuid.uuid4().hex[:6].upper()}").strip()
                pkg_name = str(pkg.get("name") or "").strip()
                if not pkg_name:
                    continue
                mult = float(pkg.get("multiplier", 1.0))
                pkg_cursor = self._next_cursor(conn)
                conn.execute(
                    """
                    INSERT INTO product_packages (package_id, sku_id, name, multiplier, is_default, deleted, updated_cursor)
                    VALUES (?, ?, ?, ?, ?, 0, ?)
                    ON CONFLICT(package_id) DO UPDATE SET
                        name = excluded.name,
                        multiplier = excluded.multiplier,
                        is_default = excluded.is_default,
                        deleted = 0,
                        updated_cursor = excluded.updated_cursor
                    """,
                    (pkg_id, sku, pkg_name, mult, int(bool(pkg.get("isDefault", False))), pkg_cursor),
                )

            for bc in barcodes or []:
                bc_code = str(bc.get("barcode", "")).strip()
                if not bc_code:
                    continue
                mult = float(bc.get("multiplier", 1.0))
                unit = str(bc.get("unitName", base_unit)).strip() or base_unit
                ch_id = bc.get("characteristicId") or None
                pkg_id = bc.get("packageId") or None
                bc_cursor = self._next_cursor(conn)
                conn.execute(
                    """
                    INSERT INTO barcodes (barcode, sku_id, characteristic_id, package_id, multiplier, unit_name, deleted, updated_cursor)
                    VALUES (?, ?, ?, ?, ?, ?, 0, ?)
                    ON CONFLICT(barcode) DO UPDATE SET
                        sku_id = excluded.sku_id,
                        characteristic_id = excluded.characteristic_id,
                        package_id = excluded.package_id,
                        multiplier = excluded.multiplier,
                        unit_name = excluded.unit_name,
                        deleted = 0,
                        updated_cursor = excluded.updated_cursor
                    """,
                    (bc_code, sku, ch_id, pkg_id, mult, unit, bc_cursor),
                )
        return self.get_product(sku)

    def add_characteristic(self, sku_id: str, name: str, code: str | None = None, characteristic_id: str | None = None) -> dict[str, Any]:
        prod = self.get_product(sku_id)
        ch_id = (characteristic_id or f"CH-{uuid.uuid4().hex[:6].upper()}").strip()
        return self.upsert_product(
            sku_id=prod["skuId"],
            article=prod["article"],
            name=prod["name"],
            base_unit=prod["baseUnit"],
            track_expiry=prod["trackExpiry"],
            track_marking=prod["trackMarking"],
            series_policy=prod["seriesPolicy"],
            characteristics=[{"characteristicId": ch_id, "name": name, "code": code}],
        )

    def add_package(
        self,
        sku_id: str,
        name: str,
        multiplier: float,
        is_default: bool = False,
        package_id: str | None = None,
    ) -> dict[str, Any]:
        prod = self.get_product(sku_id)
        pkg_id = (package_id or f"PKG-{uuid.uuid4().hex[:6].upper()}").strip()
        return self.upsert_product(
            sku_id=prod["skuId"],
            article=prod["article"],
            name=prod["name"],
            base_unit=prod["baseUnit"],
            track_expiry=prod["trackExpiry"],
            track_marking=prod["trackMarking"],
            series_policy=prod["seriesPolicy"],
            packages=[{"packageId": pkg_id, "name": name, "multiplier": multiplier, "isDefault": is_default}],
        )

    def update_product_image_hash(self, sku_id: str, image_hash: str) -> dict[str, Any]:
        with self._lock, self._connect() as conn:
            row = conn.execute("SELECT sku_id FROM products WHERE sku_id = ?", (sku_id,)).fetchone()
            if not row:
                raise DomainError(404, "PRODUCT_NOT_FOUND", f"Товар {sku_id} не найден")
            cursor = self._next_cursor(conn)
            conn.execute(
                "UPDATE products SET image_hash = ?, updated_cursor = ?, updated_at = ? WHERE sku_id = ?",
                (image_hash, cursor, utc_now_iso(), sku_id),
            )
        return self.get_product(sku_id)

    def get_product(self, sku_id: str) -> dict[str, Any]:
        with self._lock, self._connect() as conn:
            p = conn.execute("SELECT * FROM products WHERE sku_id = ?", (sku_id,)).fetchone()
            if not p:
                raise DomainError(404, "PRODUCT_NOT_FOUND", f"Товар {sku_id} не найден")
            bcs = conn.execute(
                "SELECT barcode, characteristic_id, package_id, multiplier, unit_name FROM barcodes WHERE sku_id = ? AND deleted = 0",
                (sku_id,),
            ).fetchall()
            chars = conn.execute(
                "SELECT characteristic_id, name, code FROM product_characteristics WHERE sku_id = ? AND deleted = 0 ORDER BY name ASC",
                (sku_id,),
            ).fetchall()
            pkgs = conn.execute(
                "SELECT package_id, name, multiplier, is_default FROM product_packages WHERE sku_id = ? AND deleted = 0 ORDER BY multiplier ASC",
                (sku_id,),
            ).fetchall()
            return {
                "skuId": p["sku_id"],
                "article": p["article"],
                "name": p["name"],
                "baseUnit": p["base_unit"],
                "trackExpiry": bool(p["track_expiry"]),
                "trackMarking": bool(p["track_marking"]),
                "seriesPolicy": p["series_policy"],
                "imageHash": p["image_hash"],
                "characteristics": [
                    {"characteristicId": c["characteristic_id"], "skuId": sku_id, "name": c["name"], "code": c["code"]}
                    for c in chars
                ],
                "packages": [
                    {
                        "packageId": pk["package_id"],
                        "skuId": sku_id,
                        "name": pk["name"],
                        "multiplier": float(pk["multiplier"]),
                        "isDefault": bool(pk["is_default"]),
                    }
                    for pk in pkgs
                ],
                "barcodes": [
                    {
                        "barcode": b["barcode"],
                        "characteristicId": b["characteristic_id"],
                        "packageId": b["package_id"],
                        "multiplier": float(b["multiplier"]),
                        "unitName": b["unit_name"],
                    }
                    for b in bcs
                ],
            }

    def list_products(self) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            prods = conn.execute("SELECT * FROM products WHERE deleted = 0 ORDER BY article ASC").fetchall()
            if not prods:
                return []
            bcs_by_sku: dict[str, list[dict[str, Any]]] = {}
            for b in conn.execute(
                "SELECT sku_id, barcode, characteristic_id, package_id, multiplier, unit_name FROM barcodes WHERE deleted = 0"
            ).fetchall():
                bcs_by_sku.setdefault(b["sku_id"], []).append(
                    {
                        "barcode": b["barcode"],
                        "characteristicId": b["characteristic_id"],
                        "packageId": b["package_id"],
                        "multiplier": float(b["multiplier"]),
                        "unitName": b["unit_name"],
                    }
                )
            chars_by_sku: dict[str, list[dict[str, Any]]] = {}
            for c in conn.execute(
                "SELECT sku_id, characteristic_id, name, code FROM product_characteristics WHERE deleted = 0 ORDER BY name ASC"
            ).fetchall():
                chars_by_sku.setdefault(c["sku_id"], []).append(
                    {"characteristicId": c["characteristic_id"], "skuId": c["sku_id"], "name": c["name"], "code": c["code"]}
                )
            pkgs_by_sku: dict[str, list[dict[str, Any]]] = {}
            for pk in conn.execute(
                "SELECT sku_id, package_id, name, multiplier, is_default FROM product_packages WHERE deleted = 0 ORDER BY multiplier ASC"
            ).fetchall():
                pkgs_by_sku.setdefault(pk["sku_id"], []).append(
                    {
                        "packageId": pk["package_id"],
                        "skuId": pk["sku_id"],
                        "name": pk["name"],
                        "multiplier": float(pk["multiplier"]),
                        "isDefault": bool(pk["is_default"]),
                    }
                )
            return [
                {
                    "skuId": p["sku_id"],
                    "article": p["article"],
                    "name": p["name"],
                    "baseUnit": p["base_unit"],
                    "trackExpiry": bool(p["track_expiry"]),
                    "trackMarking": bool(p["track_marking"]),
                    "seriesPolicy": p["series_policy"],
                    "imageHash": p["image_hash"],
                    "characteristics": chars_by_sku.get(p["sku_id"], []),
                    "packages": pkgs_by_sku.get(p["sku_id"], []),
                    "barcodes": bcs_by_sku.get(p["sku_id"], []),
                }
                for p in prods
            ]

    # --- Receiving Import & Document Lifecycle ---

    def import_receiving_document(self, payload: dict[str, Any]) -> dict[str, Any]:
        doc_number = str(payload.get("docNumber", "")).strip()
        if not doc_number:
            raise DomainError(400, "INVALID_DOC", "Укажите номер документа (docNumber)")
        lines = payload.get("lines") or []
        if not lines:
            raise DomainError(400, "EMPTY_LINES", "Документ приёмки должен содержать хотя бы одну строку")

        doc_id = str(payload.get("docId") or f"DOC-{uuid.uuid4().hex[:8].upper()}").strip()
        warehouse_id = str(payload.get("warehouseId") or self.default_warehouse_id).strip()
        doc_type = str(payload.get("docType") or "RECEIVING").strip().upper()
        counterparty = str(payload.get("counterpartyName") or "Поставщик").strip()
        allow_unexpected = bool(payload.get("allowUnexpectedSku", doc_type != "SHIPPING"))
        allow_over = bool(payload.get("allowOverReceipt", doc_type == "INVENTORY"))
        require_cell_scan = bool(payload.get("requireCellScan", False))
        blind_count = bool(payload.get("blindCount", False))
        use_pallets = bool(payload.get("usePallets", False))

        for line in lines:
            sku_id = str(line.get("skuId") or "").strip()
            if not sku_id:
                raise DomainError(400, "INVALID_LINE", "В строке приёмки отсутствует skuId")
            has_product_meta = bool(
                line.get("name")
                or line.get("article")
                or line.get("barcode")
                or line.get("barcodes")
                or line.get("seriesPolicy")
                or line.get("characteristicName")
            )
            with self._lock, self._connect() as conn:
                exists = conn.execute("SELECT 1 FROM products WHERE sku_id = ?", (sku_id,)).fetchone()
            if not exists or has_product_meta:
                barcodes_list: list[dict[str, Any]] = []
                ch_id = line.get("characteristicId") or None
                if line.get("barcode"):
                    barcodes_list.append(
                        {
                            "barcode": str(line["barcode"]).strip(),
                            "characteristicId": ch_id,
                            "multiplier": float(line.get("multiplier", 1.0)),
                            "unitName": str(line.get("unitName") or line.get("baseUnit") or "шт"),
                        }
                    )
                for extra_bc in line.get("barcodes") or []:
                    if isinstance(extra_bc, str):
                        barcodes_list.append({"barcode": extra_bc, "characteristicId": ch_id, "multiplier": 1.0, "unitName": "шт"})
                    elif isinstance(extra_bc, dict):
                        barcodes_list.append(extra_bc)

                chars_list = []
                if ch_id and line.get("characteristicName"):
                    chars_list.append({"characteristicId": ch_id, "name": str(line["characteristicName"])})

                if not exists:
                    self.upsert_product(
                        sku_id=sku_id,
                        article=str(line.get("article") or sku_id),
                        name=str(line.get("name") or f"Товар {sku_id}"),
                        base_unit=str(line.get("baseUnit") or "шт"),
                        track_expiry=bool(line.get("trackExpiry", False)),
                        track_marking=bool(line.get("trackMarking", False)),
                        series_policy=str(line.get("seriesPolicy") or "NONE"),
                        characteristics=chars_list,
                        barcodes=barcodes_list,
                    )
                elif barcodes_list or chars_list or line.get("seriesPolicy"):
                    existing_prod = self.get_product(sku_id)
                    self.upsert_product(
                        sku_id=sku_id,
                        article=str(line.get("article") or existing_prod["article"]),
                        name=str(line.get("name") or existing_prod["name"]),
                        base_unit=str(line.get("baseUnit") or existing_prod["baseUnit"]),
                        track_expiry=existing_prod["trackExpiry"],
                        track_marking=existing_prod["trackMarking"],
                        series_policy=str(line.get("seriesPolicy") or existing_prod["seriesPolicy"]),
                        characteristics=chars_list,
                        barcodes=barcodes_list,
                    )

        with self._lock, self._connect() as conn:
            existing_doc = conn.execute("SELECT status FROM warehouse_documents WHERE doc_id = ?", (doc_id,)).fetchone()
            if existing_doc and existing_doc["status"] == "COMPLETED":
                raise DomainError(409, "DOC_COMPLETED", f"Документ {doc_number} уже завершён и не может быть перезаписан")

            cursor = self._next_cursor(conn)
            conn.execute(
                """
                INSERT INTO warehouse_documents
                (doc_id, warehouse_id, doc_number, doc_type, status, counterparty_name,
                 allow_unexpected_sku, allow_over_receipt, require_cell_scan, blind_count, use_pallets, version, updated_cursor, created_at)
                VALUES (?, ?, ?, ?, 'NEW', ?, ?, ?, ?, ?, ?, 1, ?, ?)
                ON CONFLICT(doc_id) DO UPDATE SET
                    doc_number = excluded.doc_number,
                    doc_type = excluded.doc_type,
                    counterparty_name = excluded.counterparty_name,
                    allow_unexpected_sku = excluded.allow_unexpected_sku,
                    allow_over_receipt = excluded.allow_over_receipt,
                    require_cell_scan = excluded.require_cell_scan,
                    blind_count = excluded.blind_count,
                    use_pallets = excluded.use_pallets,
                    version = warehouse_documents.version + 1,
                    updated_cursor = excluded.updated_cursor
                """,
                (
                    doc_id,
                    warehouse_id,
                    doc_number,
                    doc_type,
                    counterparty,
                    int(allow_unexpected),
                    int(allow_over),
                    int(require_cell_scan),
                    int(blind_count),
                    int(use_pallets),
                    cursor,
                    utc_now_iso(),
                ),
            )
            if not existing_doc or existing_doc["status"] == "NEW":
                conn.execute("DELETE FROM document_lines WHERE doc_id = ?", (doc_id,))

            # Автоматическая сортировка маршрута обхода по ячейкам, если routeOrder не передан
            ordered_lines = list(enumerate(lines, start=1))
            if doc_type == "SHIPPING" and not any(l.get("routeOrder") for l in lines):
                ordered_lines.sort(key=lambda pair: str(pair[1].get("expectedCellId") or pair[1].get("cellCode") or "ZZZ"))

            for seq_pos, (orig_idx, line) in enumerate(ordered_lines, start=1):
                raw_line_id = str(line.get("lineId") or f"{doc_id}-L{orig_idx}").strip()
                # Защита от коллизии line_id с другим документом (напр., когда форма прислала L-1)
                owner = conn.execute("SELECT doc_id FROM document_lines WHERE line_id = ?", (raw_line_id,)).fetchone()
                line_id = f"{doc_id}-{raw_line_id}" if (owner and owner["doc_id"] != doc_id) else raw_line_id
                sku_id = str(line["skuId"]).strip()
                ch_id = line.get("characteristicId") or None
                planned_qty = float(line.get("plannedQty", 0.0))
                if planned_qty < 0:
                    raise DomainError(400, "INVALID_QTY", f"Отрицательный план по {sku_id}")
                cell_id = line.get("expectedCellId") or line.get("cellCode")
                route_order = int(line.get("routeOrder") or seq_pos)
                expected_expiry = line.get("expectedExpiryDate") or None
                planned_batch = (str(line.get("plannedBatchNumber") or line.get("batchNumber") or "").strip()) or None
                planned_expiry = (str(line.get("plannedExpiryDate") or line.get("expiryDate") or "").strip()) or None
                conn.execute(
                    """
                    INSERT INTO document_lines
                    (line_id, doc_id, sku_id, characteristic_id, expected_cell_id, route_order,
                     expected_expiry_date, planned_batch_number, planned_expiry_date, shortage_reported, planned_qty, actual_qty, conflict_state)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, 0.0, 'NONE')
                    ON CONFLICT(line_id) DO UPDATE SET
                        characteristic_id = excluded.characteristic_id,
                        planned_qty = excluded.planned_qty,
                        expected_cell_id = excluded.expected_cell_id,
                        route_order = excluded.route_order,
                        expected_expiry_date = excluded.expected_expiry_date,
                        planned_batch_number = excluded.planned_batch_number,
                        planned_expiry_date = excluded.planned_expiry_date
                    """,
                    (line_id, doc_id, sku_id, ch_id, cell_id, route_order, expected_expiry, planned_batch, planned_expiry, planned_qty),
                )
        return self.get_document_detail(doc_id)

    def list_documents(self, warehouse_id: str | None = None, mask_blind: bool = False) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            if warehouse_id:
                rows = conn.execute(
                    "SELECT doc_id FROM warehouse_documents WHERE warehouse_id = ? ORDER BY created_at DESC",
                    (warehouse_id,),
                ).fetchall()
            else:
                rows = conn.execute("SELECT doc_id FROM warehouse_documents ORDER BY created_at DESC").fetchall()
            return [self._build_document_dto(conn, r["doc_id"], mask_blind=mask_blind) for r in rows]

    def get_document_detail(self, doc_id: str, mask_blind: bool = False) -> dict[str, Any]:
        with self._lock, self._connect() as conn:
            return self._build_document_dto(conn, doc_id, mask_blind=mask_blind)

    def _build_document_dto(self, conn: sqlite3.Connection, doc_id: str, mask_blind: bool = False) -> dict[str, Any]:
        doc = conn.execute("SELECT * FROM warehouse_documents WHERE doc_id = ?", (doc_id,)).fetchone()
        if not doc:
            raise DomainError(404, "DOC_NOT_FOUND", f"Документ {doc_id} не найден")

        participants = conn.execute(
            """
            SELECT p.operator_id, o.display_name, p.joined_at, p.last_seen_at
            FROM document_participants p
            JOIN operators o ON o.operator_id = p.operator_id
            WHERE p.doc_id = ?
            ORDER BY p.joined_at ASC
            """,
            (doc_id,),
        ).fetchall()

        lines = conn.execute(
            """
            SELECT l.*, pr.article, pr.name AS product_name, pr.base_unit, pr.image_hash, pr.series_policy,
                   ch.name AS characteristic_name
            FROM document_lines l
            JOIN products pr ON pr.sku_id = l.sku_id
            LEFT JOIN product_characteristics ch ON ch.characteristic_id = l.characteristic_id
            WHERE l.doc_id = ?
            ORDER BY l.route_order ASC, l.line_id ASC
            """,
            (doc_id,),
        ).fetchall()

        valid_events = conn.execute(
            """
            SELECT s.*, o.display_name AS operator_name, pk.name AS package_name
            FROM scan_events s
            JOIN operators o ON o.operator_id = s.operator_id
            LEFT JOIN product_packages pk ON pk.package_id = s.package_id
            WHERE s.doc_id = ? AND s.processing_state NOT IN ('QUARANTINED_DOC_CLOSED', 'DUPLICATE_CIS')
            """,
            (doc_id,),
        ).fetchall()

        op_by_dim: dict[str, dict[str, float]] = {}
        op_names_by_dim: dict[str, dict[str, float]] = {}
        series_by_dim: dict[str, dict[tuple[str | None, str | None], float]] = {}
        pkg_by_dim: dict[str, dict[str, dict[str, Any]]] = {}
        container_by_dim: dict[str, dict[str, float]] = {}
        cis_by_dim: dict[str, dict[str, float]] = {}

        for ev in valid_events:
            if not ev["sku_id"]:
                continue
            dim = ev["line_id"]
            qty = float(ev["qty_delta"])
            op_by_dim.setdefault(dim, {})
            op_by_dim[dim][ev["operator_id"]] = round(op_by_dim[dim].get(ev["operator_id"], 0.0) + qty, 3)
            op_names_by_dim.setdefault(dim, {})
            op_names_by_dim[dim][ev["operator_name"]] = round(op_names_by_dim[dim].get(ev["operator_name"], 0.0) + qty, 3)

            if ev["batch_number"] or ev["expiry_date"]:
                skey = (ev["batch_number"], ev["expiry_date"])
                series_by_dim.setdefault(dim, {})
                series_by_dim[dim][skey] = round(series_by_dim[dim].get(skey, 0.0) + qty, 3)

            if ev["package_id"]:
                pmap = pkg_by_dim.setdefault(dim, {})
                entry = pmap.setdefault(
                    ev["package_id"],
                    {"packageId": ev["package_id"], "packageName": ev["package_name"] or ev["package_id"], "packageQty": 0.0, "baseQty": 0.0},
                )
                entry["packageQty"] = round(entry["packageQty"] + float(ev["package_qty"] or 0.0), 3)
                entry["baseQty"] = round(entry["baseQty"] + qty, 3)

            if ev["container_id"]:
                cmap = container_by_dim.setdefault(dim, {})
                cmap[ev["container_id"]] = round(cmap.get(ev["container_id"], 0.0) + qty, 3)

            if ev["serial_or_cis"]:
                cismap = cis_by_dim.setdefault(dim, {})
                cismap[ev["serial_or_cis"]] = round(cismap.get(ev["serial_or_cis"], 0.0) + qty, 3)

        quarantine_count = conn.execute(
            "SELECT COUNT(*) AS c FROM scan_events WHERE doc_id = ? AND processing_state = 'QUARANTINED_DOC_CLOSED'",
            (doc_id,),
        ).fetchone()["c"]

        return {
            "docId": doc["doc_id"],
            "warehouseId": doc["warehouse_id"],
            "docNumber": doc["doc_number"],
            "docType": doc["doc_type"],
            "status": doc["status"],
            "counterpartyName": doc["counterparty_name"],
            "allowUnexpectedSku": bool(doc["allow_unexpected_sku"]),
            "allowOverReceipt": bool(doc["allow_over_receipt"]),
            "requireCellScan": bool(doc["require_cell_scan"]),
            "blindCount": bool(doc["blind_count"]),
            "usePallets": bool(doc["use_pallets"]),
            "external1cRef": doc["external_1c_ref"],
            "version": int(doc["version"]),
            "completedBy": doc["completed_by"],
            "completedAt": doc["completed_at"],
            "comment": doc["comment"],
            "quarantinedCount": int(quarantine_count),
            "activeOperators": [p["operator_id"] for p in participants],
            "activeOperatorNames": [p["display_name"] for p in participants],
            "participantDetails": [
                {
                    "operatorId": p["operator_id"],
                    "displayName": p["display_name"],
                    "joinedAt": p["joined_at"],
                    "lastSeenAt": p["last_seen_at"] or p["joined_at"],
                }
                for p in participants
            ],
            "lines": [
                self._line_dto(
                    l,
                    op_by_dim,
                    op_names_by_dim,
                    series_by_dim,
                    pkg_by_dim,
                    container_by_dim,
                    cis_by_dim,
                    hide_plan=bool(mask_blind and bool(doc["blind_count"]) and doc["status"] != "COMPLETED"),
                )
                for l in lines
            ],
        }

    def _line_dto(
        self,
        l: sqlite3.Row,
        op_by_dim: dict[str, dict[str, float]],
        op_names_by_dim: dict[str, dict[str, float]],
        series_by_dim: dict[str, dict[tuple[str | None, str | None], float]],
        pkg_by_dim: dict[str, dict[str, dict[str, Any]]],
        container_by_dim: dict[str, dict[str, float]],
        cis_by_dim: dict[str, dict[str, float]],
        hide_plan: bool = False,
    ) -> dict[str, Any]:
        dim = l["line_id"]
        return {
            "lineId": l["line_id"],
            "skuId": l["sku_id"],
            "characteristicId": l["characteristic_id"],
            "characteristicName": l["characteristic_name"],
            "article": l["article"],
            "productName": l["product_name"],
            "baseUnit": l["base_unit"],
            "seriesPolicy": l["series_policy"],
            "imageHash": l["image_hash"],
            "expectedCellId": l["expected_cell_id"],
            "routeOrder": int(l["route_order"] or 0),
            "expectedExpiryDate": l["expected_expiry_date"],
            "plannedBatchNumber": l["planned_batch_number"],
            "plannedExpiryDate": l["planned_expiry_date"],
            "shortageReported": bool(l["shortage_reported"]),
            "recountRequired": bool(l["recount_required"]),
            "recountQty": float(l["recount_qty"]) if l["recount_qty"] is not None else None,
            "recountBy": l["recount_by"],
            "plannedQty": None if hide_plan else round(float(l["planned_qty"]), 3),
            "plannedQtyHidden": hide_plan,
            "actualQty": round(float(l["actual_qty"]), 3),
            "conflictState": l["conflict_state"],
            "operatorBreakdown": {k: v for k, v in op_by_dim.get(dim, {}).items() if v != 0.0},
            "operatorBreakdownNames": {k: v for k, v in op_names_by_dim.get(dim, {}).items() if v != 0.0},
            "seriesBreakdown": [
                {
                    "batchNumber": k[0],
                    "expiryDate": k[1],
                    "qty": v,
                    "isNewSeries": bool(
                        (k[0] and k[0] != l["planned_batch_number"])
                        or (k[1] and k[1] != l["planned_expiry_date"])
                    ),
                }
                for k, v in series_by_dim.get(dim, {}).items()
                if v > 0.0
            ],
            "packageBreakdown": [v for v in pkg_by_dim.get(dim, {}).values() if v["baseQty"] > 0.0],
            "containerBreakdown": {k: v for k, v in container_by_dim.get(dim, {}).items() if v > 0.0},
            "markingCodes": [cis for cis, q in cis_by_dim.get(dim, {}).items() if q > 0.0],
        }

    def join_document(self, doc_id: str, operator_id: str, last_seen_at: str | None = None) -> dict[str, Any]:
        now = last_seen_at or utc_now_iso()
        with self._lock, self._connect() as conn:
            doc = conn.execute("SELECT * FROM warehouse_documents WHERE doc_id = ?", (doc_id,)).fetchone()
            if not doc:
                raise DomainError(404, "DOC_NOT_FOUND", f"Документ {doc_id} не найден")
            if doc["status"] in ("COMPLETED", "CANCELLED"):
                raise DomainError(409, "DOC_CLOSED", "Нельзя подключиться к завершённому документу")

            conn.execute(
                """
                INSERT INTO document_participants (doc_id, operator_id, joined_at, last_seen_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT(doc_id, operator_id) DO UPDATE SET last_seen_at = excluded.last_seen_at
                """,
                (doc_id, operator_id, now, now),
            )
            cursor = self._next_cursor(conn)
            if doc["status"] == "NEW":
                conn.execute(
                    "UPDATE warehouse_documents SET status = 'IN_PROGRESS', version = version + 1, updated_cursor = ? WHERE doc_id = ?",
                    (cursor, doc_id),
                )
            else:
                conn.execute("UPDATE warehouse_documents SET updated_cursor = ? WHERE doc_id = ?", (cursor, doc_id))
            return self._build_document_dto(conn, doc_id, mask_blind=True)

    def touch_operator_presence(self, operator_id: str, doc_id: str | None = None, timestamp_iso: str | None = None) -> None:
        ts = timestamp_iso or utc_now_iso()
        with self._lock, self._connect() as conn:
            if doc_id:
                conn.execute(
                    "UPDATE document_participants SET last_seen_at = ? WHERE doc_id = ? AND operator_id = ?",
                    (ts, doc_id, operator_id),
                )
            else:
                conn.execute(
                    "UPDATE document_participants SET last_seen_at = ? WHERE operator_id = ?",
                    (ts, operator_id),
                )

    # --- Idempotent Multi-User Scan Events ---

    def push_scan_events(
        self,
        events: list[dict[str, Any]],
        auth_operator_id: str,
        device_id: str,
    ) -> dict[str, Any]:
        acks: list[dict[str, Any]] = []
        touched_doc_ids: set[str] = set()

        with self._lock, self._connect() as conn:
            now_iso = utc_now_iso()
            conn.execute("BEGIN IMMEDIATE")
            for ev in events:
                event_id = str(ev.get("eventId") or "").strip()
                doc_id = str(ev.get("docId") or "").strip()
                raw_barcode = str(ev.get("rawBarcode") or "").strip()
                source = str(ev.get("source") or "MANUAL_INPUT").strip().upper()
                scanned_at = str(ev.get("scannedAt") or now_iso)
                operator_id = auth_operator_id
                ev_device_id = str(ev.get("deviceId") or device_id)

                if not event_id or not doc_id or not raw_barcode:
                    acks.append({"eventId": event_id or "missing", "status": "REJECTED", "message": "Неполные поля события"})
                    continue

                if source not in ("BROADCAST_INTENT", "KEYBOARD_WEDGE", "MANUAL_INPUT", "CAMERA_MLKIT"):
                    source = "MANUAL_INPUT"

                # 1. Идемпотентность по UUID eventId
                existing = conn.execute("SELECT processing_state FROM scan_events WHERE event_id = ?", (event_id,)).fetchone()
                if existing:
                    acks.append({"eventId": event_id, "status": "DUPLICATE", "message": "Событие уже обработано ранее"})
                    touched_doc_ids.add(doc_id)
                    continue

                doc = conn.execute("SELECT * FROM warehouse_documents WHERE doc_id = ?", (doc_id,)).fetchone()
                if not doc:
                    acks.append({"eventId": event_id, "status": "REJECTED", "message": f"Документ {doc_id} не найден"})
                    continue

                # 2. Разбор GS1 + поиск товара, характеристики и упаковки
                parsed = parse_gs1(raw_barcode)
                sku_id = ev.get("skuId")
                characteristic_id = ev.get("characteristicId") or None
                package_id = ev.get("packageId") or None
                package_qty = float(ev["packageQty"]) if ev.get("packageQty") is not None else None
                multiplier = 1.0

                placeholders = ",".join("?" for _ in parsed.lookup_candidates)
                bc_row = conn.execute(
                    f"SELECT sku_id, characteristic_id, package_id, multiplier FROM barcodes WHERE barcode IN ({placeholders}) AND deleted = 0 LIMIT 1",
                    parsed.lookup_candidates,
                ).fetchone()
                if bc_row:
                    if not sku_id:
                        sku_id = bc_row["sku_id"]
                    if not characteristic_id and bc_row["characteristic_id"]:
                        characteristic_id = bc_row["characteristic_id"]
                    if not package_id and bc_row["package_id"]:
                        package_id = bc_row["package_id"]
                    multiplier = float(bc_row["multiplier"])
                elif not sku_id:
                    prod_row = conn.execute(
                        "SELECT sku_id FROM products WHERE (article = ? OR sku_id = ?) AND deleted = 0 LIMIT 1",
                        (raw_barcode, raw_barcode),
                    ).fetchone()
                    if prod_row:
                        sku_id = prod_row["sku_id"]

                # Если указана упаковка вручную — берём её коэффициент
                if package_id:
                    pkg_row = conn.execute(
                        "SELECT multiplier FROM product_packages WHERE package_id = ? AND deleted = 0",
                        (package_id,),
                    ).fetchone()
                    if pkg_row:
                        multiplier = float(pkg_row["multiplier"])

                if ev.get("qtyDelta") is not None:
                    qty_delta = float(ev["qtyDelta"])
                    if package_qty is None and package_id and multiplier > 0:
                        package_qty = round(qty_delta / multiplier, 3)
                else:
                    p_qty = package_qty if package_qty is not None else 1.0
                    package_qty = p_qty
                    qty_delta = round(p_qty * multiplier, 3)

                serial_or_cis = ev.get("serialOrCis") or parsed.serial_or_cis
                batch_number = ev.get("batchNumber") or parsed.batch_number
                expiry_date = ev.get("expiryDate") or parsed.expiry_date_iso
                container_id = (str(ev.get("containerId") or "").strip()) or None

                # 3. Если документ уже закрыт -> в карантин
                if doc["status"] in ("COMPLETED", "CANCELLED"):
                    conn.execute(
                        """
                        INSERT INTO scan_events
                        (event_id, doc_id, operator_id, device_id, sku_id, characteristic_id, package_id, package_qty,
                         raw_barcode, gtin, serial_or_cis, batch_number, expiry_date, cell_id, container_id,
                         qty_delta, source, processing_state, scanned_at, received_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'QUARANTINED_DOC_CLOSED', ?, ?)
                        """,
                        (
                            event_id, doc_id, operator_id, ev_device_id, sku_id, characteristic_id, package_id, package_qty,
                            raw_barcode, ev.get("gtin") or parsed.gtin, serial_or_cis, batch_number, expiry_date,
                            ev.get("cellId"), container_id, qty_delta, source, scanned_at, now_iso,
                        ),
                    )
                    acks.append(
                        {
                            "eventId": event_id,
                            "status": "QUARANTINED_DOC_CLOSED",
                            "message": "Документ уже завершён: скан помещён в карантин для разбора",
                        }
                    )
                    touched_doc_ids.add(doc_id)
                    continue

                if not sku_id:
                    acks.append(
                        {
                            "eventId": event_id,
                            "status": "REJECTED",
                            "message": f"Штрихкод/артикул '{raw_barcode}' не найден в каталоге",
                        }
                    )
                    continue

                prod_info = conn.execute("SELECT series_policy FROM products WHERE sku_id = ?", (sku_id,)).fetchone()
                series_policy = prod_info["series_policy"] if prod_info else "NONE"

                requested_line = ev.get("lineId")
                matches = conn.execute(
                    """
                    SELECT * FROM document_lines
                    WHERE doc_id = ? AND sku_id = ? AND COALESCE(characteristic_id, '') = COALESCE(?, '')
                      AND (? IS NULL OR line_id = ?)
                    LIMIT 2
                    """,
                    (doc_id, sku_id, characteristic_id, requested_line, requested_line),
                ).fetchall()
                if len(matches) > 1 or (requested_line and not matches):
                    acks.append({"eventId": event_id, "status": "REJECTED", "message": "Выберите строку плана"})
                    continue
                line = matches[0] if matches else None
                if ev.get("fillRemaining") is True:
                    if doc["doc_type"] != "RECEIVING" or not requested_line or line is None or qty_delta <= 0:
                        acks.append({"eventId": event_id, "status": "REJECTED", "message": "Недоступная строка приёмки"})
                        continue
                    if round(line["actual_qty"] + qty_delta, 6) > line["planned_qty"]:
                        acks.append({"eventId": event_id, "status": "CONFLICT_OVER_RECEIPT", "message": "Остаток уже изменился"})
                        touched_doc_ids.add(doc_id)
                        continue

                if line is not None:
                    batch_number = batch_number or line["planned_batch_number"]
                    expiry_date = expiry_date or line["planned_expiry_date"]

                if series_policy == "REQUIRED_EXPIRY":
                    batch_number = None
                elif series_policy == "REQUIRED_BATCH":
                    expiry_date = None
                if expiry_date and series_policy in ("REQUIRED_EXPIRY", "REQUIRED_BATCH_AND_EXPIRY", "OPTIONAL"):
                    try:
                        valid = date.fromisoformat(expiry_date).isoformat() == expiry_date
                    except (TypeError, ValueError):
                        valid = False
                    if not valid:
                        acks.append({"eventId": event_id, "status": "REJECTED", "message": "INVALID_EXPIRY_DATE"})
                        continue

                # 4. Проверка политики серий и сроков годности 1С
                if qty_delta > 0:
                    if series_policy == "REQUIRED_EXPIRY" and not expiry_date:
                        acks.append(
                            {
                                "eventId": event_id,
                                "status": "REJECTED",
                                "message": "SERIES_EXPIRY_REQUIRED: для товара обязательно указать срок годности",
                            }
                        )
                        continue
                    if series_policy == "REQUIRED_BATCH" and not batch_number:
                        acks.append({"eventId": event_id, "status": "REJECTED", "message": "SERIES_BATCH_REQUIRED"})
                        continue
                    if series_policy == "REQUIRED_BATCH_AND_EXPIRY" and (not batch_number or not expiry_date):
                        acks.append(
                            {
                                "eventId": event_id,
                                "status": "REJECTED",
                                "message": "SERIES_REQUIRED: для товара обязательно указать партию и срок годности",
                            }
                        )
                        continue

                # 5. Защита от дублей уникального кода маркировки КИЗ («Честный ЗНАК») в оффлайне
                if serial_or_cis and qty_delta > 0:
                    cis_sum = conn.execute(
                        """
                        SELECT COALESCE(SUM(qty_delta), 0.0) AS total
                        FROM scan_events
                        WHERE doc_id = ? AND serial_or_cis = ?
                          AND processing_state NOT IN ('QUARANTINED_DOC_CLOSED', 'DUPLICATE_CIS')
                        """,
                        (doc_id, serial_or_cis),
                    ).fetchone()["total"]
                    if float(cis_sum) > 0.0:
                        conn.execute(
                            """
                            INSERT INTO scan_events
                            (event_id, doc_id, operator_id, device_id, sku_id, characteristic_id, package_id, package_qty,
                             raw_barcode, gtin, serial_or_cis, batch_number, expiry_date, cell_id, container_id,
                             qty_delta, source, processing_state, scanned_at, received_at)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0.0, ?, 'DUPLICATE_CIS', ?, ?)
                            """,
                            (
                                event_id, doc_id, operator_id, ev_device_id, sku_id, characteristic_id, package_id, package_qty,
                                raw_barcode, ev.get("gtin") or parsed.gtin, serial_or_cis, batch_number, expiry_date,
                                ev.get("cellId"), container_id, source, scanned_at, now_iso,
                            ),
                        )
                        acks.append(
                            {
                                "eventId": event_id,
                                "status": "DUPLICATE_CIS",
                                "message": f"Код маркировки КИЗ '{serial_or_cis}' уже отсканирован в этой приёмке",
                            }
                        )
                        touched_doc_ids.add(doc_id)
                        continue

                # 6. Обновляем присутствие участника
                conn.execute(
                    """
                    INSERT INTO document_participants (doc_id, operator_id, joined_at, last_seen_at)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT(doc_id, operator_id) DO UPDATE SET last_seen_at = excluded.last_seen_at
                    """,
                    (doc_id, operator_id, now_iso, now_iso),
                )

                if line is None:
                    if not bool(doc["allow_unexpected_sku"]):
                        acks.append(
                            {
                                "eventId": event_id,
                                "status": "REJECTED",
                                "message": "Товар/характеристика отсутствует в накладной (пересорт запрещён)",
                            }
                        )
                        continue
                    new_actual = max(0.0, round(qty_delta, 3))
                    line_id = f"UNEXP-{uuid.uuid4().hex[:8].upper()}"
                    conn.execute(
                        """
                        INSERT INTO document_lines
                        (line_id, doc_id, sku_id, characteristic_id, expected_cell_id, planned_qty, actual_qty, conflict_state)
                        VALUES (?, ?, ?, ?, ?, 0.0, ?, 'UNEXPECTED_SKU')
                        """,
                        (line_id, doc_id, sku_id, characteristic_id, ev.get("cellId"), new_actual),
                    )
                    proc_state = "CONFLICT_UNEXPECTED_SKU"
                    ack_msg = "Товар/характеристика вне плана накладной (пересорт)"
                else:
                    line_id = line["line_id"]
                    # Контроль ячейки отбора (для адресной отгрузки с require_cell_scan=1)
                    if doc["doc_type"] == "SHIPPING" and bool(doc["require_cell_scan"]) and line["expected_cell_id"] and qty_delta > 0:
                        scanned_cell = (str(ev.get("cellId") or "").strip())
                        if not scanned_cell or scanned_cell.upper() != str(line["expected_cell_id"]).strip().upper():
                            acks.append(
                                {
                                    "eventId": event_id,
                                    "status": "REJECTED",
                                    "message": f"WRONG_CELL: отбор должен идти из ячейки '{line['expected_cell_id']}'",
                                }
                            )
                            continue

                    planned = float(line["planned_qty"])
                    new_actual = max(0.0, round(float(line["actual_qty"]) + qty_delta, 3))
                    fefo_violated = (
                        doc["doc_type"] == "SHIPPING"
                        and qty_delta > 0
                        and line["expected_expiry_date"]
                        and expiry_date
                        and expiry_date > line["expected_expiry_date"]
                    )
                    if planned == 0.0:
                        conflict_state = "UNEXPECTED_SKU"
                        proc_state = "CONFLICT_UNEXPECTED_SKU"
                        ack_msg = "Товар вне плана накладной (пересорт)"
                    elif new_actual > planned and not bool(doc["allow_over_receipt"]):
                        conflict_state = "OVER_RECEIPT"
                        proc_state = "CONFLICT_OVER_RECEIPT"
                        ack_msg = f"Превышение плана: факт {new_actual} > план {planned}"
                    elif fefo_violated:
                        conflict_state = "FEFO_VIOLATION"
                        proc_state = "CONFLICT_FEFO"
                        ack_msg = f"Нарушение FEFO: отсканирован срок {expiry_date}, требуется не позже {line['expected_expiry_date']}"
                    else:
                        conflict_state = "NONE"
                        proc_state = "ACCEPTED"
                        ack_msg = None

                    conn.execute(
                        """
                        UPDATE document_lines
                        SET actual_qty = ?, conflict_state = ?, shortage_reported = 0,
                            first_counted_by = COALESCE(first_counted_by, ?)
                        WHERE line_id = ?
                        """,
                        (new_actual, conflict_state, operator_id, line["line_id"]),
                    )

                conn.execute(
                    """
                    INSERT INTO scan_events
                    (line_id, event_id, doc_id, operator_id, device_id, sku_id, characteristic_id, package_id, package_qty,
                     raw_barcode, gtin, serial_or_cis, batch_number, expiry_date, cell_id, container_id,
                     qty_delta, source, processing_state, scanned_at, received_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        line_id, event_id, doc_id, operator_id, ev_device_id, sku_id, characteristic_id, package_id, package_qty,
                        raw_barcode, ev.get("gtin") or parsed.gtin, serial_or_cis, batch_number, expiry_date,
                        ev.get("cellId"), container_id, qty_delta, source, proc_state, scanned_at, now_iso,
                    ),
                )

                cursor = self._next_cursor(conn)
                new_status = "IN_PROGRESS" if doc["status"] == "NEW" else doc["status"]
                conn.execute(
                    "UPDATE warehouse_documents SET status = ?, version = version + 1, updated_cursor = ? WHERE doc_id = ?",
                    (new_status, cursor, doc_id),
                )
                acks.append({"eventId": event_id, "status": proc_state, "message": ack_msg})
                touched_doc_ids.add(doc_id)

            updated_docs = [self._build_document_dto(conn, d_id, mask_blind=True) for d_id in sorted(touched_doc_ids)]

        return {"acks": acks, "updatedDocuments": updated_docs}

    def complete_document(
        self,
        doc_id: str,
        operator_id: str,
        accept_discrepancies: bool = False,
        force_with_stale_participants: bool = False,
        stale_threshold_sec: int = 120,
        comment: str = "",
        has_onec_remote: bool = False,
    ) -> dict[str, Any]:
        with self._lock, self._connect() as conn:
            doc = conn.execute("SELECT * FROM warehouse_documents WHERE doc_id = ?", (doc_id,)).fetchone()
            if not doc:
                raise DomainError(404, "DOC_NOT_FOUND", f"Документ {doc_id} не найден")
            if doc["status"] == "COMPLETED":
                raise DomainError(409, "ALREADY_COMPLETED", "Документ уже завершён")

            now_ts = datetime.now(timezone.utc).timestamp()

            # 1. Проверка: не остались ли другие участники приёмки в оффлайне с невыгруженным Outbox
            if not force_with_stale_participants and not accept_discrepancies:
                other_parts = conn.execute(
                    """
                    SELECT p.operator_id, o.display_name, p.last_seen_at
                    FROM document_participants p
                    JOIN operators o ON o.operator_id = p.operator_id
                    WHERE p.doc_id = ? AND p.operator_id != ?
                    """,
                    (doc_id, operator_id),
                ).fetchall()
                stale: list[dict[str, Any]] = []
                for p in other_parts:
                    seen_ts = parse_iso_ts(p["last_seen_at"])
                    age = int(max(0.0, now_ts - seen_ts))
                    if age > stale_threshold_sec:
                        stale.append(
                            {
                                "operatorId": p["operator_id"],
                                "displayName": p["display_name"],
                                "lastSeenAt": p["last_seen_at"],
                                "offlineSeconds": age,
                            }
                        )
                if stale:
                    raise DomainError(
                        409,
                        "STALE_PARTICIPANTS_WARNING",
                        "Часть участников приёмки давно не выходила на связь — возможно, у них есть невыгруженные оффлайн-сканы.",
                        details={"staleParticipants": stale},
                    )

            doc_before = self._build_document_dto(conn, doc_id)
            discrepancies: list[dict[str, Any]] = []
            for l in doc_before["lines"]:
                planned = float(l["plannedQty"])
                actual = float(l["actualQty"])
                if l["recountRequired"] or l["conflictState"] != "NONE" or abs(planned - actual) > 1e-6:
                    c_state = (
                        "RECOUNT_REQUIRED"
                        if l["recountRequired"]
                        else (l["conflictState"] if l["conflictState"] != "NONE" else "SHORTAGE")
                    )
                    discrepancies.append(
                        {
                            "skuId": l["skuId"],
                            "characteristicId": l["characteristicId"],
                            "characteristicName": l["characteristicName"],
                            "article": l["article"],
                            "productName": l["productName"],
                            "plannedQty": planned,
                            "actualQty": actual,
                            "conflictState": c_state,
                        }
                    )

            if discrepancies and not accept_discrepancies:
                raise DomainError(
                    409,
                    "DISCREPANCIES_REQUIRE_CONFIRMATION",
                    "В документе есть расхождения по количеству или пересорт. Подтвердите завершение с расхождениями.",
                    details={"discrepancies": discrepancies},
                )

            completed_at = utc_now_iso()
            ext_ref = f"1C-{doc['doc_number']}-{uuid.uuid4().hex[:6].upper()}"
            cursor = self._next_cursor(conn)

            conn.execute(
                """
                INSERT INTO document_participants (doc_id, operator_id, joined_at, last_seen_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT(doc_id, operator_id) DO UPDATE SET last_seen_at = excluded.last_seen_at
                """,
                (doc_id, operator_id, completed_at, completed_at),
            )
            participants = conn.execute(
                """
                SELECT o.external_1c_id, o.display_name
                FROM document_participants p
                JOIN operators o ON o.operator_id = p.operator_id
                WHERE p.doc_id = ?
                """,
                (doc_id,),
            ).fetchall()
            comp_op = conn.execute("SELECT external_1c_id FROM operators WHERE operator_id = ?", (operator_id,)).fetchone()

            conn.execute(
                """
                UPDATE warehouse_documents
                SET status = 'COMPLETED', external_1c_ref = ?, completed_by = ?, completed_at = ?,
                    comment = ?, version = version + 1, updated_cursor = ?
                WHERE doc_id = ?
                """,
                (ext_ref, operator_id, completed_at, comment, cursor, doc_id),
            )

            commit_id = str(uuid.uuid4())
            commit_payload = {
                "commitId": commit_id,
                "docId": doc_id,
                "docNumber": doc["doc_number"],
                "docType": doc["doc_type"],
                "completedByOperator1cId": comp_op["external_1c_id"] if comp_op else operator_id,
                "participants": [p["external_1c_id"] for p in participants],
                "participantNames": [p["display_name"] for p in participants],
                "completedAt": completed_at,
                "comment": comment,
                "lines": [
                    {
                        "lineId": l["lineId"],
                        "skuId": l["skuId"],
                        "characteristicId": l["characteristicId"],
                        "characteristicName": l["characteristicName"],
                        "article": l["article"],
                        "cellId": l["expectedCellId"],
                        "plannedQty": l["plannedQty"],
                        "actualQty": l["actualQty"],
                        "deltaQty": round(float(l["actualQty"]) - float(l["plannedQty"]), 3),
                        "recountBy": l["recountBy"],
                        "conflictState": l["conflictState"],
                        "seriesBreakdown": l["seriesBreakdown"],
                        "packageBreakdown": l["packageBreakdown"],
                        "containerBreakdown": l["containerBreakdown"],
                        "markingCodes": l["markingCodes"],
                    }
                    for l in doc_before["lines"]
                ],
            }
            init_delivery_status = "PENDING" if has_onec_remote else "LOCAL_ONLY"
            conn.execute(
                """
                INSERT INTO onec_commits
                (commit_id, doc_id, doc_number, external_1c_ref, payload_json, delivery_status, attempts, committed_at)
                VALUES (?, ?, ?, ?, ?, ?, 0, ?)
                """,
                (
                    commit_id,
                    doc_id,
                    doc["doc_number"],
                    ext_ref,
                    json.dumps(commit_payload, ensure_ascii=False),
                    init_delivery_status,
                    completed_at,
                ),
            )
            doc_dto = self._build_document_dto(conn, doc_id)

        return {
            "docId": doc_id,
            "status": "COMPLETED",
            "external1cDocRef": ext_ref,
            "document": doc_dto,
            "onecCommitPayload": commit_payload,
        }

    # --- Sync (Bootstrap & Delta) ---

    def get_bootstrap(self, warehouse_id: str) -> dict[str, Any]:
        return self.get_delta(warehouse_id=warehouse_id, since_cursor=0)

    def get_delta(self, warehouse_id: str, since_cursor: int) -> dict[str, Any]:
        with self._lock, self._connect() as conn:
            cur_row = conn.execute("SELECT val FROM sync_seq WHERE id = 1").fetchone()
            current_cursor = int(cur_row["val"])

            products = conn.execute(
                "SELECT * FROM products WHERE updated_cursor > ? ORDER BY updated_cursor ASC",
                (since_cursor,),
            ).fetchall()
            characteristics = conn.execute(
                "SELECT * FROM product_characteristics WHERE updated_cursor > ? ORDER BY updated_cursor ASC",
                (since_cursor,),
            ).fetchall()
            packages = conn.execute(
                "SELECT * FROM product_packages WHERE updated_cursor > ? ORDER BY updated_cursor ASC",
                (since_cursor,),
            ).fetchall()
            barcodes = conn.execute(
                "SELECT * FROM barcodes WHERE updated_cursor > ? ORDER BY updated_cursor ASC",
                (since_cursor,),
            ).fetchall()
            cells = conn.execute(
                "SELECT * FROM cells WHERE warehouse_id = ? AND updated_cursor > ? ORDER BY updated_cursor ASC",
                (warehouse_id, since_cursor),
            ).fetchall()
            operators = conn.execute(
                "SELECT * FROM operators WHERE updated_cursor > ? ORDER BY updated_cursor ASC",
                (since_cursor,),
            ).fetchall()
            doc_rows = conn.execute(
                "SELECT doc_id FROM warehouse_documents WHERE warehouse_id = ? AND updated_cursor > ? ORDER BY updated_cursor ASC",
                (warehouse_id, since_cursor),
            ).fetchall()

            return {
                "cursor": current_cursor,
                "hasMore": False,
                "products": [
                    {
                        "skuId": p["sku_id"],
                        "article": p["article"],
                        "name": p["name"],
                        "baseUnit": p["base_unit"],
                        "trackExpiry": bool(p["track_expiry"]),
                        "trackMarking": bool(p["track_marking"]),
                        "seriesPolicy": p["series_policy"],
                        "imageHash": p["image_hash"],
                        "deleted": bool(p["deleted"]),
                        "updatedCursor": int(p["updated_cursor"]),
                    }
                    for p in products
                ],
                "characteristics": [
                    {
                        "characteristicId": c["characteristic_id"],
                        "skuId": c["sku_id"],
                        "name": c["name"],
                        "code": c["code"],
                    }
                    for c in characteristics
                    if not bool(c["deleted"])
                ],
                "packages": [
                    {
                        "packageId": pk["package_id"],
                        "skuId": pk["sku_id"],
                        "name": pk["name"],
                        "multiplier": float(pk["multiplier"]),
                        "isDefault": bool(pk["is_default"]),
                    }
                    for pk in packages
                    if not bool(pk["deleted"])
                ],
                "barcodes": [
                    {
                        "barcode": b["barcode"],
                        "skuId": b["sku_id"],
                        "characteristicId": b["characteristic_id"],
                        "packageId": b["package_id"],
                        "multiplier": float(b["multiplier"]),
                        "unitName": b["unit_name"],
                    }
                    for b in barcodes
                    if not bool(b["deleted"])
                ],
                "cells": [
                    {"cellId": c["cell_id"], "code": c["code"], "zone": c["zone"]}
                    for c in cells
                    if not bool(c["deleted"])
                ],
                "operators": [
                    {
                        "operatorId": o["operator_id"],
                        "displayName": o["display_name"],
                        "role": o["role"],
                        "badgeSha256": o["badge_sha256"],
                        "pinArgon2Hash": o["offline_pin_hash"],
                        "active": bool(o["active"]),
                    }
                    for o in operators
                ],
                "documents": [self._build_document_dto(conn, d["doc_id"], mask_blind=True) for d in doc_rows],
            }

    # --- Audit & 1C Commit Logs ---

    def list_scan_events(self, doc_id: str | None = None, limit: int = 100) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            if doc_id:
                rows = conn.execute(
                    """
                    SELECT s.*, o.display_name AS operator_name, p.name AS product_name, ch.name AS characteristic_name
                    FROM scan_events s
                    LEFT JOIN operators o ON o.operator_id = s.operator_id
                    LEFT JOIN products p ON p.sku_id = s.sku_id
                    LEFT JOIN product_characteristics ch ON ch.characteristic_id = s.characteristic_id
                    WHERE s.doc_id = ?
                    ORDER BY s.received_at DESC
                    LIMIT ?
                    """,
                    (doc_id, limit),
                ).fetchall()
            else:
                rows = conn.execute(
                    """
                    SELECT s.*, o.display_name AS operator_name, p.name AS product_name, ch.name AS characteristic_name
                    FROM scan_events s
                    LEFT JOIN operators o ON o.operator_id = s.operator_id
                    LEFT JOIN products p ON p.sku_id = s.sku_id
                    LEFT JOIN product_characteristics ch ON ch.characteristic_id = s.characteristic_id
                    ORDER BY s.received_at DESC
                    LIMIT ?
                    """,
                    (limit,),
                ).fetchall()
            return [dict(r) for r in rows]

    def list_onec_commits(self, limit: int = 30) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM onec_commits ORDER BY committed_at DESC LIMIT ?",
                (limit,),
            ).fetchall()
            result = []
            for r in rows:
                d = dict(r)
                d["payload"] = json.loads(d.pop("payload_json"))
                result.append(d)
            return result

    def get_pending_onec_commits(self, limit: int = 20) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                """
                SELECT * FROM onec_commits
                WHERE delivery_status IN ('PENDING', 'FAILED_RETRY')
                ORDER BY committed_at ASC
                LIMIT ?
                """,
                (limit,),
            ).fetchall()
            result = []
            for r in rows:
                d = dict(r)
                d["payload"] = json.loads(d.pop("payload_json"))
                result.append(d)
            return result

    def mark_onec_commit_result(
        self,
        commit_id: str,
        delivered: bool,
        external_ref: str | None = None,
        error: str | None = None,
    ) -> None:
        now = utc_now_iso()
        with self._lock, self._connect() as conn:
            row = conn.execute("SELECT doc_id, external_1c_ref FROM onec_commits WHERE commit_id = ?", (commit_id,)).fetchone()
            if not row:
                return
            if delivered:
                final_ref = external_ref or row["external_1c_ref"]
                conn.execute(
                    """
                    UPDATE onec_commits
                    SET delivery_status = 'DELIVERED', attempts = attempts + 1, last_error = NULL,
                        external_1c_ref = ?, delivered_at = ?
                    WHERE commit_id = ?
                    """,
                    (final_ref, now, commit_id),
                )
                conn.execute(
                    "UPDATE warehouse_documents SET external_1c_ref = ? WHERE doc_id = ?",
                    (final_ref, row["doc_id"]),
                )
            else:
                conn.execute(
                    """
                    UPDATE onec_commits
                    SET delivery_status = 'FAILED_RETRY', attempts = attempts + 1, last_error = ?
                    WHERE commit_id = ?
                    """,
                    (error or "Unknown delivery error", commit_id),
                )

    def save_device_log(self, device_id: str, operator_id: str | None, app_version: str | None, log_text: str) -> dict[str, Any]:
        now = utc_now_iso()
        with self._lock, self._connect() as conn:
            cur = conn.execute(
                "INSERT INTO tsd_logs (device_id, operator_id, app_version, log_text, created_at) VALUES (?, ?, ?, ?, ?)",
                (device_id, operator_id, app_version, log_text[:65536], now),
            )
            return {"id": cur.lastrowid, "deviceId": device_id, "createdAt": now}

    def list_device_logs(self, limit: int = 20) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            rows = conn.execute("SELECT * FROM tsd_logs ORDER BY id DESC LIMIT ?", (limit,)).fetchall()
            return [dict(r) for r in rows]

    # --- Phase 3: Shortage signal, Cell Stock, Transfer (Putaway/Move) & Lookup ---

    def report_line_shortage(self, doc_id: str, line_id: str, operator_id: str, comment: str = "") -> dict[str, Any]:
        with self._lock, self._connect() as conn:
            line = conn.execute(
                "SELECT * FROM document_lines WHERE doc_id = ? AND line_id = ?",
                (doc_id, line_id),
            ).fetchone()
            if not line:
                raise DomainError(404, "LINE_NOT_FOUND", f"Строка {line_id} не найдена в документе {doc_id}")
            conn.execute(
                "UPDATE document_lines SET shortage_reported = 1, conflict_state = 'CELL_SHORTAGE' WHERE line_id = ?",
                (line_id,),
            )
            cursor = self._next_cursor(conn)
            conn.execute(
                "UPDATE warehouse_documents SET version = version + 1, updated_cursor = ? WHERE doc_id = ?",
                (cursor, doc_id),
            )
            conn.execute(
                "INSERT INTO tsd_logs (device_id, operator_id, app_version, log_text, created_at) VALUES (?, ?, ?, ?, ?)",
                (
                    "SHORTAGE-ALERT",
                    operator_id,
                    "bff",
                    f"[CELL_SHORTAGE] doc={doc_id} line={line_id} cell={line['expected_cell_id']} comment={comment}",
                    utc_now_iso(),
                ),
            )
            return self._build_document_dto(conn, doc_id)

    def adjust_cell_stock(
        self,
        sku_id: str,
        cell_code: str,
        qty_delta: float,
        characteristic_id: str = "",
        batch_number: str = "",
        expiry_date: str = "",
    ) -> float:
        now = utc_now_iso()
        with self._lock, self._connect() as conn:
            row = conn.execute(
                """
                SELECT qty FROM cell_stock
                WHERE sku_id = ? AND characteristic_id = ? AND cell_code = ? AND batch_number = ? AND expiry_date = ?
                """,
                (sku_id, characteristic_id, cell_code, batch_number, expiry_date),
            ).fetchone()
            new_qty = max(0.0, round((float(row["qty"]) if row else 0.0) + qty_delta, 3))
            conn.execute(
                """
                INSERT INTO cell_stock (sku_id, characteristic_id, cell_code, batch_number, expiry_date, qty, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(sku_id, characteristic_id, cell_code, batch_number, expiry_date) DO UPDATE SET
                    qty = excluded.qty,
                    updated_at = excluded.updated_at
                """,
                (sku_id, characteristic_id, cell_code, batch_number, expiry_date, new_qty, now),
            )
            return new_qty

    def transfer_stock(
        self,
        operator_id: str,
        raw_barcode: str,
        from_cell: str,
        to_cell: str,
        qty: float,
        batch_number: str = "",
        expiry_date: str = "",
    ) -> dict[str, Any]:
        fc = from_cell.strip().upper()
        tc = to_cell.strip().upper()
        if not fc or not tc or fc == tc:
            raise DomainError(400, "INVALID_CELLS", "Укажите разные ячейки «Откуда» и «Куда»")
        if qty <= 0:
            raise DomainError(400, "INVALID_QTY", "Количество перемещения должно быть > 0")

        parsed = parse_gs1(raw_barcode)
        with self._lock, self._connect() as conn:
            placeholders = ",".join("?" for _ in parsed.lookup_candidates)
            bc = conn.execute(
                f"SELECT sku_id, characteristic_id, multiplier FROM barcodes WHERE barcode IN ({placeholders}) AND deleted = 0 LIMIT 1",
                parsed.lookup_candidates,
            ).fetchone()
            if bc:
                sku_id = bc["sku_id"]
                ch_id = bc["characteristic_id"] or ""
            else:
                pr = conn.execute(
                    "SELECT sku_id FROM products WHERE (article = ? OR sku_id = ?) AND deleted = 0 LIMIT 1",
                    (raw_barcode.strip(), raw_barcode.strip()),
                ).fetchone()
                if not pr:
                    raise DomainError(404, "SKU_NOT_FOUND", f"Товар '{raw_barcode}' не найден")
                sku_id = pr["sku_id"]
                ch_id = ""

        batch = batch_number or parsed.batch_number or ""
        expiry = expiry_date or parsed.expiry_date_iso or ""
        rem_from = self.adjust_cell_stock(sku_id, fc, -qty, ch_id, batch, expiry)
        new_to = self.adjust_cell_stock(sku_id, tc, qty, ch_id, batch, expiry)
        move_id = f"MOV-{uuid.uuid4().hex[:8].upper()}"
        now = utc_now_iso()
        with self._lock, self._connect() as conn:
            conn.execute(
                """
                INSERT INTO stock_movements
                (movement_id, operator_id, sku_id, characteristic_id, from_cell, to_cell, qty, batch_number, expiry_date, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (move_id, operator_id, sku_id, ch_id or None, fc, tc, qty, batch or None, expiry or None, now),
            )
        return {
            "movementId": move_id,
            "skuId": sku_id,
            "characteristicId": ch_id or None,
            "fromCell": fc,
            "toCell": tc,
            "qty": qty,
            "fromCellRemaining": rem_from,
            "toCellQty": new_to,
            "createdAt": now,
        }

    def lookup_code(self, code: str) -> dict[str, Any]:
        q = code.strip()
        if not q:
            raise DomainError(400, "EMPTY_CODE", "Укажите штрихкод товара или код ячейки")

        with self._lock, self._connect() as conn:
            # 1. Проверяем, не код ли это складской ячейки
            cell_row = conn.execute(
                "SELECT * FROM cells WHERE UPPER(code) = UPPER(?) OR UPPER(cell_id) = UPPER(?) LIMIT 1",
                (q, q),
            ).fetchone()
            stock_in_cell = conn.execute(
                """
                SELECT cs.*, p.article, p.name AS product_name, p.base_unit, p.image_hash
                FROM cell_stock cs
                JOIN products p ON p.sku_id = cs.sku_id
                WHERE UPPER(cs.cell_code) = UPPER(?) AND cs.qty > 0
                ORDER BY cs.expiry_date ASC, p.name ASC
                """,
                (cell_row["code"] if cell_row else q,),
            ).fetchall()
            if cell_row or stock_in_cell:
                cell_code = cell_row["code"] if cell_row else q.upper()
                return {
                    "type": "CELL",
                    "cellCode": cell_code,
                    "zone": cell_row["zone"] if cell_row else "STORAGE",
                    "items": [
                        {
                            "skuId": r["sku_id"],
                            "article": r["article"],
                            "productName": r["product_name"],
                            "baseUnit": r["base_unit"],
                            "imageHash": r["image_hash"],
                            "batchNumber": r["batch_number"] or None,
                            "expiryDate": r["expiry_date"] or None,
                            "qty": float(r["qty"]),
                        }
                        for r in stock_in_cell
                    ],
                }

            # 2. Иначе ищем товар (GS1 / штрихкод / артикул / skuId)
            parsed = parse_gs1(q)
            placeholders = ",".join("?" for _ in parsed.lookup_candidates)
            bc = conn.execute(
                f"SELECT sku_id FROM barcodes WHERE barcode IN ({placeholders}) AND deleted = 0 LIMIT 1",
                parsed.lookup_candidates,
            ).fetchone()
            sku_id = bc["sku_id"] if bc else None
            if not sku_id:
                pr = conn.execute(
                    "SELECT sku_id FROM products WHERE (UPPER(article) = UPPER(?) OR UPPER(sku_id) = UPPER(?)) AND deleted = 0 LIMIT 1",
                    (q, q),
                ).fetchone()
                sku_id = pr["sku_id"] if pr else None

            if not sku_id:
                raise DomainError(404, "LOOKUP_NOT_FOUND", f"Код '{q}' не найден среди товаров и ячеек")

            stock_rows = conn.execute(
                """
                SELECT * FROM cell_stock
                WHERE sku_id = ? AND qty > 0
                ORDER BY expiry_date ASC, cell_code ASC
                """,
                (sku_id,),
            ).fetchall()

        prod = self.get_product(sku_id)
        return {
            "type": "PRODUCT",
            "product": prod,
            "totalQty": round(sum(float(r["qty"]) for r in stock_rows), 3),
            "stockByCell": [
                {
                    "cellCode": r["cell_code"],
                    "characteristicId": r["characteristic_id"] or None,
                    "batchNumber": r["batch_number"] or None,
                    "expiryDate": r["expiry_date"] or None,
                    "qty": float(r["qty"]),
                }
                for r in stock_rows
            ],
        }

    # --- Phase 4: Blind Inventory Recount & ZPL Print Jobs ---

    def request_recount(self, doc_id: str) -> dict[str, Any]:
        """Помечает все строки с расхождением план/факт для обязательного пересчёта вторым сотрудником."""
        with self._lock, self._connect() as conn:
            doc = conn.execute("SELECT * FROM warehouse_documents WHERE doc_id = ?", (doc_id,)).fetchone()
            if not doc:
                raise DomainError(404, "DOC_NOT_FOUND", f"Документ {doc_id} не найден")
            if doc["status"] in ("COMPLETED", "CANCELLED"):
                raise DomainError(409, "DOC_CLOSED", "Документ уже завершён")

            lines = conn.execute("SELECT * FROM document_lines WHERE doc_id = ?", (doc_id,)).fetchall()
            marked = 0
            for l in lines:
                if abs(float(l["actual_qty"]) - float(l["planned_qty"])) > 1e-6 or l["conflict_state"] != "NONE":
                    conn.execute(
                        "UPDATE document_lines SET recount_required = 1 WHERE line_id = ?",
                        (l["line_id"],),
                    )
                    marked += 1

            cursor = self._next_cursor(conn)
            conn.execute(
                "UPDATE warehouse_documents SET version = version + 1, updated_cursor = ? WHERE doc_id = ?",
                (cursor, doc_id),
            )
            dto = self._build_document_dto(conn, doc_id, mask_blind=False)
            dto["recountMarkedCount"] = marked
            return dto

    def submit_line_recount(
        self,
        doc_id: str,
        line_id: str,
        operator_id: str,
        counted_qty: float,
        allow_same_operator: bool = False,
    ) -> dict[str, Any]:
        """Фиксирует контрольный пересчёт строки (Recount) другим оператором."""
        qty = round(float(counted_qty), 3)
        if qty < 0:
            raise DomainError(400, "INVALID_QTY", "Количество пересчёта не может быть отрицательным")

        now = utc_now_iso()
        with self._lock, self._connect() as conn:
            doc = conn.execute("SELECT * FROM warehouse_documents WHERE doc_id = ?", (doc_id,)).fetchone()
            if not doc:
                raise DomainError(404, "DOC_NOT_FOUND", f"Документ {doc_id} не найден")
            if doc["status"] in ("COMPLETED", "CANCELLED"):
                raise DomainError(409, "DOC_CLOSED", "Документ уже завершён")

            line = conn.execute(
                "SELECT * FROM document_lines WHERE doc_id = ? AND line_id = ?",
                (doc_id, line_id),
            ).fetchone()
            if not line:
                raise DomainError(404, "LINE_NOT_FOUND", f"Строка {line_id} не найдена в документе {doc_id}")

            first_by = line["first_counted_by"]
            if first_by and first_by == operator_id and not allow_same_operator:
                raise DomainError(
                    409,
                    "RECOUNT_SAME_OPERATOR",
                    "Пересчёт расхождения (Recount) должен выполнять другой сотрудник",
                )

            conn.execute(
                """
                UPDATE document_lines
                SET actual_qty = ?, recount_qty = ?, recount_by = ?, recount_required = 0,
                    conflict_state = 'NONE', shortage_reported = 0
                WHERE line_id = ?
                """,
                (qty, qty, operator_id, line_id),
            )
            conn.execute(
                """
                INSERT INTO document_participants (doc_id, operator_id, joined_at, last_seen_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT(doc_id, operator_id) DO UPDATE SET last_seen_at = excluded.last_seen_at
                """,
                (doc_id, operator_id, now, now),
            )
            cursor = self._next_cursor(conn)
            new_status = "IN_PROGRESS" if doc["status"] == "NEW" else doc["status"]
            conn.execute(
                "UPDATE warehouse_documents SET status = ?, version = version + 1, updated_cursor = ? WHERE doc_id = ?",
                (new_status, cursor, doc_id),
            )
            return self._build_document_dto(conn, doc_id, mask_blind=True)

    def record_print_job(
        self,
        operator_id: str | None,
        label_type: str,
        target: str,
        copies: int,
        status: str,
        zpl_text: str,
    ) -> dict[str, Any]:
        job_id = f"PRT-{uuid.uuid4().hex[:8].upper()}"
        now = utc_now_iso()
        with self._lock, self._connect() as conn:
            conn.execute(
                """
                INSERT INTO print_jobs (job_id, operator_id, label_type, target, copies, status, zpl_text, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (job_id, operator_id, label_type, target, int(copies), status, zpl_text, now),
            )
        return {
            "jobId": job_id,
            "operatorId": operator_id,
            "labelType": label_type,
            "target": target,
            "copies": int(copies),
            "status": status,
            "createdAt": now,
        }

    def list_print_jobs(self, limit: int = 30) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM print_jobs ORDER BY created_at DESC LIMIT ?",
                (limit,),
            ).fetchall()
            return [
                {
                    "jobId": r["job_id"],
                    "operatorId": r["operator_id"],
                    "labelType": r["label_type"],
                    "target": r["target"],
                    "copies": int(r["copies"]),
                    "status": r["status"],
                    "zplPreview": r["zpl_text"][:240],
                    "createdAt": r["created_at"],
                }
                for r in rows
            ]

    # --- Phase 5: Multi-Warehouse, Readiness & Prometheus Metrics ---

    def upsert_warehouse(self, warehouse_id: str, name: str, code: str | None = None, active: bool = True) -> dict[str, Any]:
        wh_id = warehouse_id.strip().upper()
        wh_name = name.strip()
        wh_code = (code or wh_id).strip().upper()
        if not wh_id or not wh_name:
            raise DomainError(400, "INVALID_WAREHOUSE", "Укажите warehouseId и название склада")
        now = utc_now_iso()
        with self._lock, self._connect() as conn:
            conn.execute(
                """
                INSERT INTO warehouses (warehouse_id, name, code, active, created_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(warehouse_id) DO UPDATE SET
                    name = excluded.name,
                    code = excluded.code,
                    active = excluded.active
                """,
                (wh_id, wh_name, wh_code, int(active), now),
            )
            row = conn.execute("SELECT * FROM warehouses WHERE warehouse_id = ?", (wh_id,)).fetchone()
            return {
                "warehouseId": row["warehouse_id"],
                "name": row["name"],
                "code": row["code"],
                "active": bool(row["active"]),
                "createdAt": row["created_at"],
            }

    def list_warehouses(self) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            rows = conn.execute("SELECT * FROM warehouses ORDER BY created_at ASC").fetchall()
            return [
                {
                    "warehouseId": r["warehouse_id"],
                    "name": r["name"],
                    "code": r["code"],
                    "active": bool(r["active"]),
                    "createdAt": r["created_at"],
                }
                for r in rows
            ]

    def check_ready(self) -> bool:
        try:
            with self._lock, self._connect() as conn:
                val = conn.execute("SELECT 1").fetchone()
                return bool(val and val[0] == 1)
        except sqlite3.Error:
            return False

    def get_metrics_snapshot(self) -> dict[str, Any]:
        with self._lock, self._connect() as conn:
            docs_by_status = {
                r["status"]: int(r["c"])
                for r in conn.execute("SELECT status, COUNT(*) AS c FROM warehouse_documents GROUP BY status").fetchall()
            }
            events_by_state = {
                r["processing_state"]: int(r["c"])
                for r in conn.execute("SELECT processing_state, COUNT(*) AS c FROM scan_events GROUP BY processing_state").fetchall()
            }
            commits_by_status = {
                r["delivery_status"]: int(r["c"])
                for r in conn.execute("SELECT delivery_status, COUNT(*) AS c FROM onec_commits GROUP BY delivery_status").fetchall()
            }
            active_ops = conn.execute("SELECT COUNT(*) AS c FROM operators WHERE active = 1").fetchone()["c"]
            wh_count = conn.execute("SELECT COUNT(*) AS c FROM warehouses WHERE active = 1").fetchone()["c"]
            print_count = conn.execute("SELECT COUNT(*) AS c FROM print_jobs").fetchone()["c"]
            return {
                "documentsByStatus": docs_by_status,
                "scanEventsByState": events_by_state,
                "onecCommitsByStatus": commits_by_status,
                "activeOperators": int(active_ops),
                "warehouses": int(wh_count),
                "printJobs": int(print_count),
            }

    # --- Free Offline Operations (WRITE_OFF, STOCK_IN, MIS_SORT, ADHOC_COUNT) ---

    def sync_free_operations(
        self,
        operator_id: str,
        device_id: str,
        warehouse_id: str,
        operations: list[dict[str, Any]],
    ) -> dict[str, Any]:
        valid_types = {"WRITE_OFF", "STOCK_IN", "MIS_SORT", "ADHOC_COUNT"}
        acks: list[dict[str, Any]] = []
        created_drafts: list[dict[str, Any]] = []
        now = utc_now_iso()

        with self._lock, self._connect() as conn:
            for op in operations:
                client_op_id = str(op.get("clientOpId") or op.get("opId") or "").strip()
                op_type = str(op.get("opType") or "").strip().upper()
                items = op.get("items") if isinstance(op.get("items"), list) else []
                if not client_op_id or op_type not in valid_types or not items:
                    acks.append(
                        {
                            "clientOpId": client_op_id,
                            "draftId": "",
                            "status": "REJECTED",
                            "message": "Некорректный тип операции, clientOpId или пустой список строк",
                        }
                    )
                    continue

                existing = conn.execute(
                    "SELECT draft_id, status FROM free_operation_drafts WHERE client_op_id = ?",
                    (client_op_id,),
                ).fetchone()
                if existing:
                    acks.append(
                        {
                            "clientOpId": client_op_id,
                            "draftId": existing["draft_id"],
                            "status": "DUPLICATE",
                            "message": "Операция уже принята ранее",
                        }
                    )
                    continue

                draft_id = f"FREE-{uuid.uuid4().hex[:8].upper()}"
                section_code = str(op.get("sectionCode") or "").strip()
                reason = str(op.get("reason") or "").strip()
                comment = str(op.get("comment") or "").strip()
                created_at = str(op.get("createdAt") or now).strip() or now

                # Обогащаем строки названиями из каталога, если передан только skuId / barcode
                normalized_items: list[dict[str, Any]] = []
                for it in items:
                    if not isinstance(it, dict):
                        continue
                    sku_id = str(it.get("skuId") or "").strip()
                    bc = str(it.get("barcode") or "").strip()
                    name = str(it.get("productName") or "").strip()
                    article = str(it.get("article") or "").strip()
                    unit = str(it.get("baseUnit") or "шт").strip() or "шт"
                    if not name and sku_id:
                        prow = conn.execute(
                            "SELECT article, name, base_unit FROM products WHERE sku_id = ?",
                            (sku_id,),
                        ).fetchone()
                        if prow:
                            article = article or prow["article"]
                            name = prow["name"]
                            unit = prow["base_unit"]
                    normalized_items.append(
                        {
                            "skuId": sku_id or bc,
                            "article": article,
                            "productName": name or sku_id or bc,
                            "barcode": bc,
                            "baseUnit": unit,
                            "qty": float(it.get("qty") or 1.0),
                            "batchNumber": str(it.get("batchNumber") or "").strip() or None,
                            "expiryDate": str(it.get("expiryDate") or "").strip() or None,
                            "characteristicId": str(it.get("characteristicId") or "").strip() or None,
                            "misSortDirection": str(it.get("misSortDirection") or "").strip() or None,
                        }
                    )

                conn.execute(
                    """
                    INSERT INTO free_operation_drafts (
                        draft_id, client_op_id, warehouse_id, op_type, section_code,
                        reason, comment, operator_id, device_id, status, items_json, created_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'DRAFT', ?, ?)
                    """,
                    (
                        draft_id,
                        client_op_id,
                        warehouse_id,
                        op_type,
                        section_code,
                        reason,
                        comment,
                        operator_id,
                        device_id,
                        json.dumps(normalized_items, ensure_ascii=False),
                        created_at,
                    ),
                )
                acks.append(
                    {
                        "clientOpId": client_op_id,
                        "draftId": draft_id,
                        "status": "ACCEPTED",
                        "message": "Черновик принят на проверку офисом",
                    }
                )
                created_drafts.append(
                    {
                        "draftId": draft_id,
                        "clientOpId": client_op_id,
                        "opType": op_type,
                        "status": "DRAFT",
                    }
                )

        return {"acks": acks, "createdCount": len(created_drafts)}

    def list_free_operations(self, warehouse_id: str | None = None, limit: int = 100) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            if warehouse_id:
                rows = conn.execute(
                    """
                    SELECT f.*, o.display_name AS operator_name
                    FROM free_operation_drafts f
                    LEFT JOIN operators o ON o.operator_id = f.operator_id
                    WHERE f.warehouse_id = ?
                    ORDER BY f.created_at DESC
                    LIMIT ?
                    """,
                    (warehouse_id, limit),
                ).fetchall()
            else:
                rows = conn.execute(
                    """
                    SELECT f.*, o.display_name AS operator_name
                    FROM free_operation_drafts f
                    LEFT JOIN operators o ON o.operator_id = f.operator_id
                    ORDER BY f.created_at DESC
                    LIMIT ?
                    """,
                    (limit,),
                ).fetchall()

            result: list[dict[str, Any]] = []
            for r in rows:
                items = json.loads(r["items_json"]) if r["items_json"] else []
                total_qty = round(sum(float(x.get("qty", 0.0)) for x in items), 3)
                result.append(
                    {
                        "draftId": r["draft_id"],
                        "clientOpId": r["client_op_id"],
                        "warehouseId": r["warehouse_id"],
                        "opType": r["op_type"],
                        "sectionCode": r["section_code"],
                        "reason": r["reason"],
                        "comment": r["comment"],
                        "operatorId": r["operator_id"],
                        "operatorName": r["operator_name"] or r["operator_id"],
                        "deviceId": r["device_id"],
                        "status": r["status"],
                        "items": items,
                        "totalQty": total_qty,
                        "createdAt": r["created_at"],
                        "reviewedAt": r["reviewed_at"],
                        "onecRef": r["onec_ref"],
                    }
                )
            return result

    def review_free_operation(
        self,
        draft_id: str,
        approve: bool,
        comment: str = "",
        has_onec_remote: bool = False,
    ) -> dict[str, Any]:
        now = utc_now_iso()
        with self._lock, self._connect() as conn:
            row = conn.execute(
                "SELECT * FROM free_operation_drafts WHERE draft_id = ?",
                (draft_id,),
            ).fetchone()
            if not row:
                raise DomainError(404, "DRAFT_NOT_FOUND", f"Черновик {draft_id} не найден")
            new_status = "APPROVED" if approve else "REJECTED"
            onec_ref = f"1C-{row['op_type']}-{uuid.uuid4().hex[:6].upper()}" if approve else None
            eff_comment = comment.strip() or row["comment"]
            conn.execute(
                """
                UPDATE free_operation_drafts
                SET status = ?, reviewed_at = ?, onec_ref = ?, comment = ?
                WHERE draft_id = ?
                """,
                (new_status, now, onec_ref, eff_comment, draft_id),
            )
            if approve:
                commit_id = f"CMT-{uuid.uuid4().hex[:8].upper()}"
                op_row = conn.execute(
                    "SELECT external_1c_id, display_name FROM operators WHERE operator_id = ?",
                    (row["operator_id"],),
                ).fetchone()
                payload = {
                    "commitId": commit_id,
                    "entityType": "FREE_OP",
                    "draftId": draft_id,
                    "opType": row["op_type"],
                    "warehouseId": row["warehouse_id"],
                    "sectionCode": row["section_code"],
                    "reason": row["reason"],
                    "comment": eff_comment,
                    "operatorId": row["operator_id"],
                    "operatorExternal1cId": op_row["external_1c_id"] if op_row else row["operator_id"],
                    "operatorName": op_row["display_name"] if op_row else row["operator_id"],
                    "items": json.loads(row["items_json"]),
                    "approvedAt": now,
                }
                delivery_status = "PENDING" if has_onec_remote else "LOCAL_ONLY"
                conn.execute(
                    """
                    INSERT INTO onec_commits (commit_id, doc_id, doc_number, external_1c_ref, payload_json, delivery_status, committed_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        commit_id,
                        draft_id,
                        draft_id,
                        onec_ref,
                        json.dumps(payload, ensure_ascii=False),
                        delivery_status,
                        now,
                    ),
                )
        items = self.list_free_operations(limit=200)
        return next(x for x in items if x["draftId"] == draft_id)
