"""Локальный эмулятор HTTP-сервиса 1С (/hs/tsd/v1) для интеграционной отладки и автотестов."""
from __future__ import annotations

import argparse
import io
import json
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import unquote, urlparse

try:
    from PIL import Image, ImageDraw
except ImportError:  # pragma: no cover
    Image = None  # type: ignore
    ImageDraw = None  # type: ignore


def _sample_png_bytes(label: str) -> bytes:
    if Image is None:
        return b"PNG"
    img = Image.new("RGB", (240, 240), color=(238, 242, 255))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle((16, 16, 224, 224), radius=20, fill=(79, 70, 229))
    d.text((32, 108), label[:20], fill=(255, 255, 255))
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return buf.getvalue()


class MockOneCServer(ThreadingHTTPServer):
    allow_reuse_address = True

    def __init__(self, host: str = "127.0.0.1", port: int = 8090) -> None:
        self.pending_batches: dict[str, dict[str, Any]] = {}
        self.acked_batches: set[str] = set()
        self.committed_by_id: dict[str, dict[str, Any]] = {}
        self.media_blobs: dict[str, bytes] = {
            "IMG-1C-MIXER": _sample_png_bytes("1C MIXER 1600W"),
        }
        self.initial_changes_sent = False
        self.changes_payload: dict[str, Any] = {
            "warehouses": [
                {"warehouseId": "MAIN-WH-01", "name": "Основной склад (из 1С)", "code": "MAIN-WH-01", "active": True}
            ],
            "operators": [
                {
                    "external1cId": "1C-USER-500",
                    "displayName": "Кладовщик из 1С",
                    "role": "RECEIVER",
                    "badgeCode": "EMP-1C-500",
                    "pin": "1234",
                    "active": True,
                }
            ],
            "products": [
                {
                    "skuId": "SKU-1C-500",
                    "article": "1C-ART-500",
                    "name": "Миксер строительный 1600Вт (из 1С)",
                    "baseUnit": "шт",
                    "trackExpiry": False,
                    "trackMarking": False,
                    "seriesPolicy": "NONE",
                    "imageFileId": "IMG-1C-MIXER",
                    "deleted": False,
                }
            ],
            "characteristics": [
                {"characteristicId": "CH-1C-PRO", "skuId": "SKU-1C-500", "name": "Серия PRO 2-скоростной", "code": "PRO"}
            ],
            "packages": [
                {"packageId": "PKG-1C-1", "skuId": "SKU-1C-500", "name": "Штука (×1)", "multiplier": 1.0, "isDefault": True}
            ],
            "barcodes": [
                {
                    "barcode": "4607111500001",
                    "skuId": "SKU-1C-500",
                    "characteristicId": "CH-1C-PRO",
                    "packageId": "PKG-1C-1",
                    "multiplier": 1.0,
                    "unitName": "шт",
                }
            ],
            "cells": [{"cellId": "CELL-1C-R1", "code": "R-01-01-01", "zone": "RECEIVING"}],
            "documents": [
                {
                    "docId": "DOC-1C-ORDER-500",
                    "docNumber": "ПР-1С-000500",
                    "counterpartyName": "ООО 1С-Поставщик",
                    "allowUnexpectedSku": True,
                    "allowOverReceipt": False,
                    "lines": [
                        {
                            "lineId": "1",
                            "skuId": "SKU-1C-500",
                            "characteristicId": "CH-1C-PRO",
                            "expectedCellId": "CELL-1C-R1",
                            "plannedQty": 3.0,
                        }
                    ],
                }
            ],
        }
        super().__init__((host, port), MockOneCHandler)


class MockOneCHandler(BaseHTTPRequestHandler):
    server: MockOneCServer  # type: ignore[assignment]

    def log_message(self, format: str, *args: Any) -> None:
        print(f"[MOCK-1C] {format % args}")

    def _send_json(self, status: int, data: dict[str, Any]) -> None:
        raw = json.dumps(data, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self) -> None:
        path = urlparse(self.path).path.rstrip("/")
        if path.endswith("/ping"):
            self._send_json(200, {"status": "ok", "extension": "ТСД_ИнтеграцияБФФ", "version": "0.8.0"})
            return
        if path.endswith("/changes"):
            if self.server.acked_batches:
                self._send_json(
                    200,
                    {
                        "batchId": None,
                        "hasMore": False,
                        "products": [],
                        "characteristics": [],
                        "packages": [],
                        "barcodes": [],
                        "cells": [],
                        "documents": [],
                    },
                )
                return
            batch_id = str(uuid.uuid4())
            payload = {"batchId": batch_id, "hasMore": False, **self.server.changes_payload}
            self.server.pending_batches[batch_id] = payload
            self._send_json(200, payload)
            return

        if "/media/" in path:
            file_id = unquote(path.rsplit("/media/", 1)[1])
            blob = self.server.media_blobs.get(file_id)
            if not blob:
                self._send_json(404, {"code": "MEDIA_NOT_FOUND", "message": file_id})
                return
            self.send_response(200)
            self.send_header("Content-Type", "image/png")
            self.send_header("Content-Length", str(len(blob)))
            self.end_headers()
            self.wfile.write(blob)
            return

        self._send_json(404, {"code": "NOT_FOUND", "message": path})

    def do_POST(self) -> None:
        path = urlparse(self.path).path.rstrip("/")
        length = int(self.headers.get("Content-Length", "0"))
        raw = self.rfile.read(length) if length > 0 else b"{}"
        body = json.loads(raw.decode("utf-8")) if raw else {}

        if "/changes/" in path and path.endswith("/ack"):
            batch_id = path.split("/changes/", 1)[1].rsplit("/ack", 1)[0]
            self.server.acked_batches.add(batch_id)
            self.server.pending_batches.pop(batch_id, None)
            self._send_json(200, {"batchId": batch_id, "status": "ACKED"})
            return

        if "/documents/" in path and path.endswith("/commit"):
            doc_id = unquote(path.split("/documents/", 1)[1].rsplit("/commit", 1)[0])
            commit_id = str(body.get("commitId") or "")
            if not commit_id:
                self._send_json(400, {"code": "MISSING_COMMIT_ID", "message": "commitId required"})
                return
            if commit_id in self.server.committed_by_id:
                prev = self.server.committed_by_id[commit_id]
                self._send_json(200, {**prev, "duplicate": True})
                return
            ref = f"1C-ПриходныйОрдер-{body.get('docNumber', doc_id)}"
            rec = {"docId": doc_id, "status": "COMMITTED", "external1cDocRef": ref, "duplicate": False, "payload": body}
            self.server.committed_by_id[commit_id] = rec
            self._send_json(200, {"docId": doc_id, "status": "COMMITTED", "external1cDocRef": ref, "duplicate": False})
            return

        if "/free-ops/" in path and path.endswith("/commit"):
            draft_id = unquote(path.split("/free-ops/", 1)[1].rsplit("/commit", 1)[0])
            commit_id = str(body.get("commitId") or "")
            if not commit_id:
                self._send_json(400, {"code": "MISSING_COMMIT_ID", "message": "commitId required"})
                return
            if commit_id in self.server.committed_by_id:
                prev = self.server.committed_by_id[commit_id]
                self._send_json(200, {**prev, "duplicate": True})
                return
            op_type = str(body.get("opType") or "FREE_OP")
            ref = f"1C-Черновик-{op_type}-{draft_id}"
            rec = {"draftId": draft_id, "status": "COMMITTED", "external1cDocRef": ref, "duplicate": False, "payload": body}
            self.server.committed_by_id[commit_id] = rec
            self._send_json(200, {"draftId": draft_id, "status": "COMMITTED", "external1cDocRef": ref, "duplicate": False})
            return

        self._send_json(404, {"code": "NOT_FOUND", "message": path})


def main() -> None:
    parser = argparse.ArgumentParser(description="Mock 1C HTTP-service (/hs/tsd/v1)")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8090)
    args = parser.parse_args()
    srv = MockOneCServer(args.host, args.port)
    print(f"Mock 1C HTTP-service запущен: http://{args.host}:{args.port}/hs/tsd/v1")
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        srv.server_close()


if __name__ == "__main__":
    main()
