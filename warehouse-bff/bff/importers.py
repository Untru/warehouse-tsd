from __future__ import annotations

import csv
import io
from typing import Any

from .database import DomainError


def parse_receiving_csv(
    csv_text: str,
    doc_number: str,
    counterparty_name: str = "Импорт CSV",
    warehouse_id: str = "MAIN-WH-01",
    allow_unexpected_sku: bool = True,
    allow_over_receipt: bool = False,
) -> dict[str, Any]:
    """
    Парсит CSV-файл накладной приёмки (поддерживает UTF-8 BOM, разделители ';' и ',').
    Ожидаемые колонки (регистронезависимо):
      skuId (или sku/артикул), article, name, barcode, baseUnit, plannedQty, cellCode
    """
    cleaned = csv_text.lstrip("\ufeff").strip()
    if not cleaned:
        raise DomainError(400, "EMPTY_CSV", "CSV-файл пуст")

    first_line = cleaned.splitlines()[0]
    delimiter = ";" if first_line.count(";") >= first_line.count(",") else ","
    reader = csv.DictReader(io.StringIO(cleaned), delimiter=delimiter)
    if not reader.fieldnames:
        raise DomainError(400, "INVALID_CSV", "Не найдены заголовки колонок CSV")

    lines: list[dict[str, Any]] = []
    for idx, raw_row in enumerate(reader, start=1):
        row = {(k or "").strip().lower(): (v or "").strip() for k, v in raw_row.items()}
        sku_id = row.get("skuid") or row.get("sku_id") or row.get("sku") or row.get("article") or row.get("артикул")
        if not sku_id:
            continue
        qty_raw = (row.get("plannedqty") or row.get("planned_qty") or row.get("qty") or row.get("количество") or "0").replace(",", ".")
        try:
            planned_qty = float(qty_raw)
        except ValueError as exc:
            raise DomainError(400, "INVALID_CSV_QTY", f"Строка {idx}: некорректное количество '{qty_raw}'") from exc

        mult_raw = (row.get("multiplier") or row.get("коэффициент") or "1").replace(",", ".")
        try:
            multiplier = float(mult_raw)
        except ValueError:
            multiplier = 1.0

        lines.append(
            {
                "lineId": f"CSV-{idx}",
                "skuId": sku_id,
                "article": row.get("article") or row.get("артикул") or sku_id,
                "name": row.get("name") or row.get("наименование") or f"Товар {sku_id}",
                "barcode": row.get("barcode") or row.get("штрихкод") or "",
                "baseUnit": row.get("baseunit") or row.get("unit") or row.get("еи") or "шт",
                "multiplier": multiplier,
                "plannedQty": planned_qty,
                "expectedCellId": row.get("cellcode") or row.get("expectedcellid") or row.get("ячейка") or None,
            }
        )

    if not lines:
        raise DomainError(400, "EMPTY_CSV_LINES", "В CSV не найдено ни одной валидной строки товара")

    return {
        "docNumber": doc_number.strip(),
        "warehouseId": warehouse_id,
        "counterpartyName": counterparty_name,
        "allowUnexpectedSku": allow_unexpected_sku,
        "allowOverReceipt": allow_over_receipt,
        "lines": lines,
    }
