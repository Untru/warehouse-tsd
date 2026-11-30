-- Схема PostgreSQL для Warehouse BFF (v2: характеристики, упаковки, серии, палеты, контроль оффлайн-участников)
-- Поддержка: Offline-first дельта-синк, совместная приёмка, идемпотентный журнал ScanEvent, аудит.

CREATE EXTENSION IF NOT EXISTS "pgcrypto";

CREATE SEQUENCE sync_cursor_seq START 1;

-- 1. Зарегистрированные устройства (ТСД, привязанные через MDM)
CREATE TABLE devices (
    device_id         TEXT PRIMARY KEY,
    serial_number     TEXT UNIQUE NOT NULL,
    model             TEXT NOT NULL,
    warehouse_id      TEXT NOT NULL,
    device_token_hash TEXT NOT NULL,
    active            BOOLEAN NOT NULL DEFAULT TRUE,
    last_seen_at      TIMESTAMPTZ,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 2. Операторы склада (кладовщики)
CREATE TABLE operators (
    operator_id     TEXT PRIMARY KEY,
    external_1c_id  TEXT UNIQUE NOT NULL,
    display_name    TEXT NOT NULL,
    role            TEXT NOT NULL CHECK (role IN ('PICKER', 'RECEIVER', 'SHIFT_LEAD', 'ADMIN')),
    badge_sha256    TEXT UNIQUE NOT NULL,
    pin_argon2_hash TEXT NOT NULL,
    active          BOOLEAN NOT NULL DEFAULT TRUE,
    updated_cursor  BIGINT NOT NULL DEFAULT nextval('sync_cursor_seq'),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_operators_cursor ON operators (updated_cursor);

-- 3. Справочник номенклатуры (зеркало 1С + политика серий + хеш WebP-превью)
CREATE TABLE products (
    sku_id          TEXT PRIMARY KEY,
    article         TEXT NOT NULL,
    name            TEXT NOT NULL,
    base_unit       TEXT NOT NULL,
    track_expiry    BOOLEAN NOT NULL DEFAULT FALSE,
    track_marking   BOOLEAN NOT NULL DEFAULT FALSE,
    series_policy   TEXT NOT NULL DEFAULT 'NONE'
                    CHECK (series_policy IN ('NONE', 'OPTIONAL', 'REQUIRED_EXPIRY', 'REQUIRED_BATCH_AND_EXPIRY')),
    image_1c_id     TEXT,
    image_hash      TEXT,
    deleted         BOOLEAN NOT NULL DEFAULT FALSE,
    updated_cursor  BIGINT NOT NULL DEFAULT nextval('sync_cursor_seq'),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_products_cursor ON products (updated_cursor);
CREATE INDEX idx_products_article ON products (article);

-- 3.1. Характеристики номенклатуры (цвет, размер, фасовка — справочник ХарактеристикиНоменклатуры 1С)
CREATE TABLE product_characteristics (
    characteristic_id TEXT PRIMARY KEY,
    sku_id            TEXT NOT NULL REFERENCES products (sku_id) ON DELETE CASCADE,
    name              TEXT NOT NULL,
    code              TEXT,
    image_hash        TEXT,
    deleted           BOOLEAN NOT NULL DEFAULT FALSE,
    updated_cursor    BIGINT NOT NULL DEFAULT nextval('sync_cursor_seq')
);
CREATE INDEX idx_characteristics_sku ON product_characteristics (sku_id);
CREATE INDEX idx_characteristics_cursor ON product_characteristics (updated_cursor);

-- 3.2. Упаковки номенклатуры (справочник УпаковкиЕдиницыИзмерения 1С)
CREATE TABLE product_packages (
    package_id      TEXT PRIMARY KEY,
    sku_id          TEXT NOT NULL REFERENCES products (sku_id) ON DELETE CASCADE,
    name            TEXT NOT NULL,
    multiplier      NUMERIC(12, 3) NOT NULL DEFAULT 1.000,
    is_default      BOOLEAN NOT NULL DEFAULT FALSE,
    deleted         BOOLEAN NOT NULL DEFAULT FALSE,
    updated_cursor  BIGINT NOT NULL DEFAULT nextval('sync_cursor_seq')
);
CREATE INDEX idx_packages_sku ON product_packages (sku_id);
CREATE INDEX idx_packages_cursor ON product_packages (updated_cursor);

-- 4. Штрихкоды (с опциональной привязкой к характеристике и упаковке)
CREATE TABLE barcodes (
    barcode           TEXT PRIMARY KEY,
    sku_id            TEXT NOT NULL REFERENCES products (sku_id) ON DELETE CASCADE,
    characteristic_id TEXT REFERENCES product_characteristics (characteristic_id),
    package_id        TEXT REFERENCES product_packages (package_id),
    multiplier        NUMERIC(12, 3) NOT NULL DEFAULT 1.000,
    unit_name         TEXT NOT NULL DEFAULT 'шт',
    deleted           BOOLEAN NOT NULL DEFAULT FALSE,
    updated_cursor    BIGINT NOT NULL DEFAULT nextval('sync_cursor_seq')
);
CREATE INDEX idx_barcodes_sku ON barcodes (sku_id);
CREATE INDEX idx_barcodes_cursor ON barcodes (updated_cursor);

-- 5. Адресные ячейки
CREATE TABLE cells (
    cell_id         TEXT PRIMARY KEY,
    warehouse_id    TEXT NOT NULL,
    code            TEXT NOT NULL,
    zone            TEXT NOT NULL,
    deleted         BOOLEAN NOT NULL DEFAULT FALSE,
    updated_cursor  BIGINT NOT NULL DEFAULT nextval('sync_cursor_seq')
);
CREATE INDEX idx_cells_warehouse_cursor ON cells (warehouse_id, updated_cursor);

-- 6. Складские документы / задания
CREATE TABLE warehouse_documents (
    doc_id               TEXT PRIMARY KEY,
    warehouse_id         TEXT NOT NULL,
    doc_number           TEXT NOT NULL,
    doc_type             TEXT NOT NULL CHECK (doc_type IN ('RECEIVING', 'SHIPPING', 'INVENTORY', 'TRANSFER')),
    status               TEXT NOT NULL CHECK (status IN ('NEW', 'IN_PROGRESS', 'COMPLETED', 'CANCELLED')),
    counterparty_name    TEXT,
    allow_unexpected_sku BOOLEAN NOT NULL DEFAULT TRUE,
    allow_over_receipt   BOOLEAN NOT NULL DEFAULT FALSE,
    external_1c_ref      TEXT,
    version              BIGINT NOT NULL DEFAULT 1,
    updated_cursor       BIGINT NOT NULL DEFAULT nextval('sync_cursor_seq'),
    completed_by         TEXT REFERENCES operators (operator_id),
    completed_at         TIMESTAMPTZ,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_docs_warehouse_cursor ON warehouse_documents (warehouse_id, updated_cursor);

-- 7. Активные участники совместной работы (с контролем last_seen_at для защиты от оффлайн-«хвостов»)
CREATE TABLE document_participants (
    doc_id        TEXT NOT NULL REFERENCES warehouse_documents (doc_id) ON DELETE CASCADE,
    operator_id   TEXT NOT NULL REFERENCES operators (operator_id),
    joined_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_seen_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (doc_id, operator_id)
);

-- 8. Материализованные строки документа (в разрезе Номенклатура + Характеристика + Ячейка)
CREATE TABLE document_lines (
    line_id           TEXT PRIMARY KEY,
    doc_id            TEXT NOT NULL REFERENCES warehouse_documents (doc_id) ON DELETE CASCADE,
    sku_id            TEXT NOT NULL REFERENCES products (sku_id),
    characteristic_id TEXT REFERENCES product_characteristics (characteristic_id),
    expected_cell_id  TEXT REFERENCES cells (cell_id),
    planned_qty       NUMERIC(12, 3) NOT NULL DEFAULT 0.000,
    actual_qty        NUMERIC(12, 3) NOT NULL DEFAULT 0.000,
    conflict_state    TEXT NOT NULL DEFAULT 'NONE'
                      CHECK (conflict_state IN ('NONE', 'OVER_RECEIPT', 'UNEXPECTED_SKU'))
);
CREATE INDEX idx_doc_lines_doc ON document_lines (doc_id);
CREATE UNIQUE INDEX uq_doc_lines_dimension
    ON document_lines (doc_id, sku_id, COALESCE(characteristic_id, ''), COALESCE(expected_cell_id, ''));

-- 9. Идемпотентный журнал событий сканирования (Append-only Ledger с полным Stock Dimension)
CREATE TABLE scan_events (
    event_id          UUID PRIMARY KEY,
    doc_id            TEXT NOT NULL REFERENCES warehouse_documents (doc_id),
    operator_id       TEXT NOT NULL REFERENCES operators (operator_id),
    device_id         TEXT NOT NULL REFERENCES devices (device_id),
    sku_id            TEXT REFERENCES products (sku_id),
    characteristic_id TEXT REFERENCES product_characteristics (characteristic_id),
    package_id        TEXT REFERENCES product_packages (package_id),
    package_qty       NUMERIC(12, 3),
    raw_barcode       TEXT NOT NULL,
    gtin              TEXT,
    serial_or_cis     TEXT,
    batch_number      TEXT,
    expiry_date       DATE,
    cell_id           TEXT REFERENCES cells (cell_id),
    container_id      TEXT,
    qty_delta         NUMERIC(12, 3) NOT NULL,
    source            TEXT NOT NULL CHECK (source IN ('BROADCAST_INTENT', 'KEYBOARD_WEDGE', 'MANUAL_INPUT', 'CAMERA_MLKIT')),
    processing_state  TEXT NOT NULL DEFAULT 'ACCEPTED'
                      CHECK (processing_state IN (
                          'ACCEPTED',
                          'CONFLICT_OVER_RECEIPT',
                          'CONFLICT_UNEXPECTED_SKU',
                          'DUPLICATE_CIS',
                          'QUARANTINED_DOC_CLOSED'
                      )),
    scanned_at        TIMESTAMPTZ NOT NULL,
    received_at       TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_scan_events_doc ON scan_events (doc_id, received_at);
CREATE INDEX idx_scan_events_operator ON scan_events (operator_id, scanned_at);
CREATE INDEX idx_scan_events_cis ON scan_events (doc_id, serial_or_cis)
    WHERE serial_or_cis IS NOT NULL;
CREATE INDEX idx_scan_events_quarantine ON scan_events (processing_state)
    WHERE processing_state = 'QUARANTINED_DOC_CLOSED';
