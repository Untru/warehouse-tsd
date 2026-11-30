from __future__ import annotations

import base64
import io
import json
import sys
import time
import urllib.request
from pathlib import Path

from PIL import Image, ImageDraw

BASE_URL = "http://127.0.0.1:8080"
TOTAL_ITEMS = 320

CATEGORIES = [
    ("Болт оцинкованный", "уп", 10, (37, 99, 235), "box"),
    ("Краска интерьерная", "банка", 4, (220, 38, 38), "bucket"),
    ("Герметик силиконовый", "шт", 12, (124, 58, 237), "tube"),
    ("Перфоратор ударный", "шт", 1, (15, 118, 110), "tool"),
    ("Лента упаковочная", "рул", 6, (217, 119, 6), "roll"),
    ("Перчатки рабочие ПВХ", "пар", 20, (22, 163, 74), "box"),
    ("Кабель силовой ВВГнг", "бухт", 2, (71, 85, 105), "roll"),
    ("Грунтовка глубокого проникновения", "кан", 4, (2, 132, 199), "bucket"),
    ("Саморез по металлу", "уп", 10, (79, 70, 229), "box"),
    ("Диск отрезной 125мм", "шт", 25, (190, 24, 93), "roll"),
]

SIZES = ["S / 10мм", "M / 20мм", "L / 40мм", "XL / 60мм", "1л Белый", "5л Серый", "10л Матовый", "310мл Прозрачный"]


def make_unique_png_b64(idx: int, article: str, base_rgb: tuple[int, int, int], shape: str) -> str:
    # Уникальный оттенок и графический силуэт для каждого из 320 товаров
    r = (base_rgb[0] + (idx * 17) % 65) % 240
    g = (base_rgb[1] + (idx * 29) % 65) % 240
    b = (base_rgb[2] + (idx * 43) % 65) % 240
    bg = (max(25, r), max(25, g), max(25, b))
    accent = (min(255, bg[0] + 65), min(255, bg[1] + 65), min(255, bg[2] + 65))

    img = Image.new("RGB", (240, 240), bg)
    draw = ImageDraw.Draw(img)

    # Рамка и фон карточки
    draw.rounded_rectangle([12, 12, 228, 228], radius=22, outline=(255, 255, 255), width=4)
    if shape == "bucket":
        draw.rounded_rectangle([66, 56, 174, 162], radius=14, fill=(245, 248, 255), outline=(15, 23, 42), width=3)
        draw.rectangle([58, 48, 182, 66], fill=accent, outline=(15, 23, 42), width=2)
    elif shape == "tube":
        draw.rounded_rectangle([92, 52, 148, 164], radius=12, fill=(245, 248, 255), outline=(15, 23, 42), width=3)
        draw.polygon([(110, 52), (130, 52), (120, 26)], fill=accent)
    elif shape == "roll":
        draw.ellipse([58, 48, 182, 168], fill=(245, 248, 255), outline=(15, 23, 42), width=4)
        draw.ellipse([96, 86, 144, 130], fill=bg, outline=(15, 23, 42), width=3)
    elif shape == "tool":
        draw.rounded_rectangle([48, 68, 188, 114], radius=12, fill=(245, 248, 255), outline=(15, 23, 42), width=3)
        draw.rounded_rectangle([92, 110, 128, 166], radius=8, fill=accent, outline=(15, 23, 42), width=3)
    else:
        draw.rounded_rectangle([54, 58, 186, 160], radius=10, fill=(245, 248, 255), outline=(15, 23, 42), width=3)
        draw.line([(54, 96), (186, 96)], fill=accent, width=6)

    # Нижняя плашка с уникальным номером SKU и артикулом
    draw.rounded_rectangle([24, 176, 216, 218], radius=10, fill=(15, 23, 42))
    draw.text((38, 190), f"{article}   #{idx:03d}", fill=(255, 255, 255))

    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return base64.b64encode(buf.getvalue()).decode("ascii")


def post_json(path: str, payload: dict) -> dict:
    data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(
        BASE_URL + path,
        data=data,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=30) as resp:
        return json.loads(resp.read().decode("utf-8"))


def main() -> None:
    count = int(sys.argv[1]) if len(sys.argv) > 1 else TOTAL_ITEMS
    t0 = time.perf_counter()
    lines = []

    print(f"Creating {count} unique products with unique WebP images on {BASE_URL}...")
    for i in range(1, count + 1):
        cat_name, unit, box_mult, rgb, shape = CATEGORIES[(i - 1) % len(CATEGORIES)]
        size_label = SIZES[(i - 1) % len(SIZES)]
        sku_id = f"SKU-S{i:03d}"
        article = f"ART-S{i:03d}"
        barcode_unit = f"4609000{i:05d}1"
        barcode_box = f"1460900{i:05d}8"
        has_series = (i % 4 == 0)
        series_policy = "REQUIRED_BATCH_AND_EXPIRY" if has_series else "NONE"
        ch_id = f"CH-S{i:03d}" if (i % 3 == 0) else None

        packages = [{"packageId": f"PKG-S{i:03d}-1", "name": f"{unit} (×1)", "multiplier": 1.0, "isDefault": True}]
        barcodes = [{"barcode": barcode_unit, "characteristicId": ch_id, "packageId": f"PKG-S{i:03d}-1", "multiplier": 1.0, "unitName": unit}]
        if box_mult > 1:
            packages.append({"packageId": f"PKG-S{i:03d}-BOX", "name": f"Короб (×{box_mult})", "multiplier": float(box_mult), "isDefault": False})
            barcodes.append({"barcode": barcode_box, "characteristicId": ch_id, "packageId": f"PKG-S{i:03d}-BOX", "multiplier": float(box_mult), "unitName": "кор"})

        post_json(
            "/api/v1/admin/products",
            {
                "skuId": sku_id,
                "article": article,
                "name": f"{cat_name} #{i:03d} ({size_label})",
                "baseUnit": unit,
                "trackExpiry": has_series,
                "seriesPolicy": series_policy,
                "characteristics": [{"characteristicId": ch_id, "name": size_label}] if ch_id else [],
                "packages": packages,
                "barcodes": barcodes,
            },
        )

        img_b64 = make_unique_png_b64(i, article, rgb, shape)
        post_json(f"/api/v1/admin/products/{sku_id}/image", {"imageBase64": img_b64})

        zone = ["A", "B", "C", "D"][(i - 1) % 4]
        rack = ((i - 1) // 16) % 20 + 1
        shelf = (i - 1) % 4 + 1
        cell = f"{zone}-{rack:02d}-{shelf:02d}-01"

        line_obj: dict = {
            "skuId": sku_id,
            "characteristicId": ch_id,
            "expectedCellId": cell,
            "plannedQty": float((i % 5 + 1) * max(1, box_mult)),
        }
        if has_series and (i % 8 == 0):
            # У половины серийных товаров задана плановая серия, у второй половины — не задана (создаём на ТСД)
            line_obj["plannedBatchNumber"] = f"B-2026-{i:03d}"
            line_obj["plannedExpiryDate"] = "2027-09-01"
        lines.append(line_obj)

        if i % 80 == 0 or i == count:
            print(f"  ... {i}/{count} products + WebP images uploaded ({time.perf_counter() - t0:.1f}s)")

    t_doc = time.perf_counter()
    doc = post_json(
        "/api/v1/admin/documents/import",
        {
            "docId": "DOC-STRESS-320",
            "docNumber": "ПР-STRESS-320",
            "docType": "RECEIVING",
            "counterpartyName": "ООО МегаПоставка (Стресс-тест 320 строк)",
            "allowUnexpectedSku": True,
            "allowOverReceipt": False,
            "usePallets": False,
            "lines": lines,
        },
    )
    print(f"Created document {doc['docNumber']} ({len(doc['lines'])} lines) in {time.perf_counter() - t_doc:.2f}s")

    # Замер производительности API на 320 строках (с gzip и без)
    auth = post_json("/api/v1/auth/badge-login", {"badgeCode": "EMP-00001", "pin": "1234", "deviceId": "TSD-01"}) if False else None
    req_login = urllib.request.Request(
        BASE_URL + "/api/v1/auth/badge-login",
        data=json.dumps({"badgeCode": "EMP-00001", "pin": "1234", "deviceId": "TSD-01"}).encode(),
        headers={"Content-Type": "application/json", "X-Device-Token": "DEV-TSD-TOKEN-001"},
        method="POST",
    )
    with urllib.request.urlopen(req_login, timeout=15) as r:
        tok = json.loads(r.read().decode())["accessToken"]

    for label, path in [
        ("GET /api/v1/docs/DOC-STRESS-320 (gzip)", "/api/v1/docs/DOC-STRESS-320"),
        ("GET /api/v1/sync/bootstrap (324 SKU + 320 lines, gzip)", "/api/v1/sync/bootstrap?warehouseId=MAIN-WH-01"),
        ("GET /api/v1/admin/overview (gzip)", "/api/v1/admin/overview"),
    ]:
        t1 = time.perf_counter()
        req = urllib.request.Request(
            BASE_URL + path,
            headers={
                "X-Device-Token": "DEV-TSD-TOKEN-001",
                "Authorization": f"Bearer {tok}",
                "Accept-Encoding": "gzip",
            },
        )
        with urllib.request.urlopen(req, timeout=30) as resp:
            raw = resp.read()
        ms = (time.perf_counter() - t1) * 1000
        print(f"BENCH {label}: {ms:.1f} ms | wire size: {len(raw) / 1024:.1f} KB")

    print(f"TOTAL TIME: {time.perf_counter() - t0:.1f}s")


if __name__ == "__main__":
    main()
