from __future__ import annotations

import socket
from typing import Any


def _clean(text: str | None, max_len: int = 44) -> str:
    if not text:
        return ""
    # Убираем управляющие ZPL-символы (^ и ~), чтобы данные не ломали разметку этикетки
    safe = str(text).replace("^", " ").replace("~", " ").replace("\r", " ").replace("\n", " ").strip()
    return safe[:max_len]


def build_product_label_zpl(
    name: str,
    article: str,
    barcode: str,
    characteristic: str | None = None,
    batch_number: str | None = None,
    expiry_date: str | None = None,
    copies: int = 1,
) -> str:
    """Этикетка товара 58x40 мм (203 dpi, UTF-8 ^CI28, Code128)."""
    pq = max(1, min(50, int(copies)))
    title = _clean(name, 34)
    art = _clean(article, 24)
    bc = _clean(barcode, 32)
    ch = _clean(characteristic, 28)
    ser = _clean(f"Партия: {batch_number or '-'}  Годен: {expiry_date or '-'}", 38) if (batch_number or expiry_date) else ""

    lines = [
        "^XA",
        "^CI28",
        "^PW464",
        "^LL320",
        f"^FO16,14^A0N,26,26^FD{title}^FS",
        f"^FO16,46^A0N,20,20^FDАрт: {art}{(' | ' + ch) if ch else ''}^FS",
    ]
    if ser:
        lines.append(f"^FO16,74^A0N,18,18^FD{ser}^FS")
        bc_y = 104
    else:
        bc_y = 84
    lines.extend(
        [
            f"^FO24,{bc_y}^BY2,2,110^BCN,110,Y,N,N^FD{bc}^FS",
            f"^PQ{pq}",
            "^XZ",
        ]
    )
    return "\n".join(lines) + "\n"


def build_pallet_label_zpl(
    container_id: str,
    doc_number: str,
    counterparty: str = "",
    items_summary: str = "",
    copies: int = 1,
) -> str:
    """Этикетка палеты / грузового места (SSCC) 100x75 мм (203 dpi)."""
    pq = max(1, min(20, int(copies)))
    pal = _clean(container_id, 28)
    doc = _clean(doc_number, 28)
    cp = _clean(counterparty, 36)
    summary = _clean(items_summary, 42)
    return "\n".join(
        [
            "^XA",
            "^CI28",
            "^PW800",
            "^LL600",
            "^FO24,20^GB752,560,3^FS",
            f"^FO44,40^A0N,44,44^FDПАЛЕТА: {pal}^FS",
            f"^FO44,98^A0N,26,26^FDДокумент: {doc}^FS",
            f"^FO44,134^A0N,24,24^FDКонтрагент: {cp or '-'}^FS",
            f"^FO44,170^A0N,22,22^FD{summary}^FS",
            f"^FO44,230^BY3,2,130^BCN,130,Y,N,N^FD{pal}^FS",
            f"^FO560,390^BQN,2,6^FDQA,{pal}|{doc}^FS",
            f"^PQ{pq}",
            "^XZ",
        ]
    ) + "\n"


def build_shipping_box_label_zpl(
    doc_number: str,
    counterparty: str,
    box_index: int = 1,
    total_boxes: int = 1,
    copies: int = 1,
) -> str:
    """Транспортная этикетка короба отгрузки 100x75 мм (203 dpi)."""
    pq = max(1, min(20, int(copies)))
    doc = _clean(doc_number, 28)
    cp = _clean(counterparty, 36)
    code = f"{doc}-{box_index}"
    return "\n".join(
        [
            "^XA",
            "^CI28",
            "^PW800",
            "^LL600",
            "^FO24,20^GB752,560,3^FS",
            f"^FO44,40^A0N,40,40^FDОТГРУЗКА: {doc}^FS",
            f"^FO44,96^A0N,28,28^FDПолучатель: {cp or '-'}^FS",
            f"^FO44,142^A0N,34,34^FDМесто: {box_index} из {max(1, total_boxes)}^FS",
            f"^FO44,220^BY3,2,140^BCN,140,Y,N,N^FD{code}^FS",
            f"^PQ{pq}",
            "^XZ",
        ]
    ) + "\n"


def send_zpl_tcp(zpl: str, host: str, port: int = 9100, timeout_sec: float = 5.0) -> dict[str, Any]:
    """Отправляет сырые байты ZPL напрямую на сетевой термопринтер (RAW TCP 9100)."""
    payload = zpl.encode("utf-8")
    with socket.create_connection((host, int(port)), timeout=timeout_sec) as sock:
        sock.sendall(payload)
    return {"sentBytes": len(payload), "host": host, "port": int(port)}
