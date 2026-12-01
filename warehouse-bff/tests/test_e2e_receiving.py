from __future__ import annotations

import base64
import io
import json
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
import uuid
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from PIL import Image

from bff.config import BffConfig
from bff.security import offline_pin_digest, sha256_hex
from bff.server import WarehouseBffServer


class EndToEndReceivingTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tmpdir = tempfile.TemporaryDirectory()
        root = Path(self.tmpdir.name)
        self.config = BffConfig(
            host="127.0.0.1",
            port=0,
            db_path=root / "test_warehouse.db",
            media_dir=root / "media",
            releases_dir=root / "releases",
            static_dir=Path(__file__).resolve().parent.parent / "static",
            default_device_token="TEST-DEV-TOKEN",
            default_warehouse_id="MAIN-WH-01",
        )
        self.server = WarehouseBffServer(self.config, seed_demo=True)
        self.port = self.server.server_address[1]
        self.base_url = f"http://127.0.0.1:{self.port}"
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self) -> None:
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=3)
        self.tmpdir.cleanup()

    def _req(
        self,
        method: str,
        path: str,
        body: dict | None = None,
        token: str | None = None,
        device_token: str | None = "TEST-DEV-TOKEN",
        headers: dict[str, str] | None = None,
    ) -> tuple[int, dict, bytes]:
        hdrs = dict(headers or {})
        if device_token is not None:
            hdrs["X-Device-Token"] = device_token
        if token is not None:
            hdrs["Authorization"] = f"Bearer {token}"
        data = None
        if body is not None:
            hdrs["Content-Type"] = "application/json"
            data = json.dumps(body).encode("utf-8")

        req = urllib.request.Request(f"{self.base_url}{path}", data=data, headers=hdrs, method=method)
        try:
            with urllib.request.urlopen(req, timeout=10) as resp:
                return resp.status, dict(resp.headers), resp.read()
        except urllib.error.HTTPError as err:
            return err.code, dict(err.headers), err.read()

    def _json(self, *args, **kwargs) -> tuple[int, dict]:
        status, _, raw = self._req(*args, **kwargs)
        return status, json.loads(raw.decode("utf-8")) if raw else {}

    def test_01_ui_and_health_endpoints(self) -> None:
        status, _, body = self._req("GET", "/health", device_token=None)
        self.assertEqual(status, 200)
        self.assertEqual(json.loads(body)["status"], "ok")

        status_admin, _, admin_html = self._req("GET", "/admin", device_token=None)
        self.assertEqual(status_admin, 200)
        self.assertIn("Загрузить приёмку", admin_html.decode("utf-8"))

        status_tsd, _, tsd_html = self._req("GET", "/tsd", device_token=None)
        self.assertEqual(status_tsd, 200)
        self.assertIn("Вход на смену", tsd_html.decode("utf-8"))

    def test_02_create_users_login_refresh_and_block(self) -> None:
        # 1. Заводим нового пользователя
        st, op = self._json(
            "POST",
            "/api/v1/admin/operators",
            {
                "displayName": "Смирнова Анна",
                "role": "RECEIVER",
                "badgeCode": "EMP-77701",
                "pin": "4321",
                "external1cId": "1C-SMIRNOVA",
            },
        )
        self.assertEqual(st, 201)
        self.assertEqual(op["badgeCode"], "EMP-77701")

        # Дубль бейджа запрещён
        st_dup, _ = self._json(
            "POST",
            "/api/v1/admin/operators",
            {"displayName": "Дубль", "role": "RECEIVER", "badgeCode": "EMP-77701", "pin": "1111"},
        )
        self.assertEqual(st_dup, 409)

        # Неверный Device Token -> 401
        st_bad_dev, _ = self._json(
            "POST",
            "/api/v1/auth/badge-login",
            {"badgeCode": "EMP-77701", "pin": "4321", "deviceId": "TSD-X"},
            device_token="WRONG-TOKEN",
        )
        self.assertEqual(st_bad_dev, 401)

        # Неверный PIN -> 401
        st_bad_pin, _ = self._json(
            "POST",
            "/api/v1/auth/badge-login",
            {"badgeCode": "EMP-77701", "pin": "0000", "deviceId": "TSD-01"},
        )
        self.assertEqual(st_bad_pin, 401)

        # Корректный вход -> JWT + refresh
        st_ok, auth = self._json(
            "POST",
            "/api/v1/auth/badge-login",
            {"badgeCode": "EMP-77701", "pin": "4321", "deviceId": "TSD-01"},
        )
        self.assertEqual(st_ok, 200)
        self.assertTrue(auth["accessToken"])
        self.assertEqual(auth["operator"]["external1cId"], "1C-SMIRNOVA")

        # Refresh токена
        st_ref, refreshed = self._json("POST", "/api/v1/auth/refresh", {"refreshToken": auth["refreshToken"]})
        self.assertEqual(st_ref, 200)
        self.assertTrue(refreshed["accessToken"])

        # Блокировка пользователя мгновенно отзывает доступ
        st_blk, _ = self._json("PATCH", f"/api/v1/admin/operators/{op['operatorId']}", {"active": False})
        self.assertEqual(st_blk, 200)
        st_after, _ = self._json("GET", "/api/v1/docs", token=refreshed["accessToken"])
        self.assertEqual(st_after, 401)

    def test_03_product_webp_image_upload_and_etag(self) -> None:
        # Генерируем тестовый PNG 600x600 и загружаем на товар
        img = Image.new("RGB", (600, 600), color=(40, 120, 210))
        buf = io.BytesIO()
        img.save(buf, format="PNG")
        b64 = base64.b64encode(buf.getvalue()).decode("ascii")

        st, prod = self._json("POST", "/api/v1/admin/products/SKU-001/image", {"imageBase64": b64})
        self.assertEqual(st, 200)
        self.assertTrue(prod["imageHash"])

        st_img, hdrs, webp_bytes = self._req("GET", "/api/v1/media/SKU-001/thumb.webp", device_token=None)
        self.assertEqual(st_img, 200)
        self.assertEqual(webp_bytes[:4], b"RIFF")
        self.assertEqual(webp_bytes[8:12], b"WEBP")
        etag = hdrs["ETag"]

        # Повторный запрос с ETag -> 304 Not Modified
        st_304, _, empty_body = self._req(
            "GET",
            "/api/v1/media/SKU-001/thumb.webp",
            device_token=None,
            headers={"If-None-Match": etag},
        )
        self.assertEqual(st_304, 304)
        self.assertEqual(empty_body, b"")

    def test_04_full_multiuser_receiving_csv_json_offline_gs1_and_commit(self) -> None:
        # 1. Заводим двух новых кладовщиков
        _, u1 = self._json(
            "POST",
            "/api/v1/admin/operators",
            {"displayName": "Оператор Один", "role": "RECEIVER", "badgeCode": "EMP-90001", "pin": "1111", "external1cId": "1C-OP1"},
        )
        _, u2 = self._json(
            "POST",
            "/api/v1/admin/operators",
            {"displayName": "Оператор Два", "role": "SHIFT_LEAD", "badgeCode": "EMP-90002", "pin": "2222", "external1cId": "1C-OP2"},
        )
        _, auth1 = self._json("POST", "/api/v1/auth/badge-login", {"badgeCode": "EMP-90001", "pin": "1111", "deviceId": "TSD-01"})
        _, auth2 = self._json("POST", "/api/v1/auth/badge-login", {"badgeCode": "EMP-90002", "pin": "2222", "deviceId": "TSD-02"})
        tok1, tok2 = auth1["accessToken"], auth2["accessToken"]

        # 2. Загружаем приёмку через CSV
        csv_text = (
            "skuId;article;name;barcode;baseUnit;plannedQty;cellCode\n"
            "SKU-CSV-1;ART-CSV-1;Кабель ВВГ 3х2.5;4607008880001;м;25;E-01-01\n"
        )
        st_csv, csv_doc = self._json(
            "POST",
            "/api/v1/admin/receiving/import-csv",
            {"docNumber": "ПР-CSV-TEST", "counterpartyName": "ООО Кабель", "csvText": csv_text},
        )
        self.assertEqual(st_csv, 201)
        self.assertEqual(len(csv_doc["lines"]), 1)

        # 3. Загружаем приёмку через JSON (формат 1С) с новым товаром внутри
        st_json, doc = self._json(
            "POST",
            "/api/v1/admin/receiving/import",
            {
                "docNumber": "ПР-E2E-100",
                "counterpartyName": "ООО СтройКомплект",
                "allowUnexpectedSku": True,
                "allowOverReceipt": False,
                "lines": [
                    {"skuId": "SKU-001", "plannedQty": 20, "expectedCellId": "CELL-A01"},
                    {"skuId": "SKU-002", "plannedQty": 2, "expectedCellId": "CELL-B03"},
                    {
                        "skuId": "SKU-NEW-9",
                        "article": "ART-9009",
                        "name": "Рулетка 5м",
                        "barcode": "4607009990009",
                        "baseUnit": "шт",
                        "plannedQty": 5,
                    },
                ],
            },
        )
        self.assertEqual(st_json, 201)
        doc_id = doc["docId"]

        # 4. Проверяем bootstrap (включая оффлайн-хеши новых операторов!)
        st_boot, boot = self._json("GET", "/api/v1/sync/bootstrap?warehouseId=MAIN-WH-01", token=tok1)
        self.assertEqual(st_boot, 200)
        cursor1 = boot["cursor"]
        op1_offline = next(o for o in boot["operators"] if o["operatorId"] == u1["operatorId"])
        self.assertEqual(op1_offline["badgeSha256"], sha256_hex("EMP-90001"))
        self.assertEqual(op1_offline["pinArgon2Hash"], offline_pin_digest("EMP-90001", "1111"))

        # 5. Оба кладовщика подключаются к совместной приёмке
        st_j1, _ = self._json("POST", f"/api/v1/docs/{doc_id}/join", {}, token=tok1)
        st_j2, joined = self._json("POST", f"/api/v1/docs/{doc_id}/join", {}, token=tok2)
        self.assertEqual(st_j1, 200)
        self.assertEqual(st_j2, 200)
        self.assertEqual(len(joined["activeOperators"]), 2)

        # 6. Кладовщик 1 сканирует коробку SKU-001 (штрихкод 14607001234564 -> multiplier 10) через Broadcast
        ev1_id = str(uuid.uuid4())
        ev1 = {
            "eventId": ev1_id,
            "docId": doc_id,
            "rawBarcode": "14607001234564",
            "source": "BROADCAST_INTENT",
        }
        st_p1, p1 = self._json("POST", "/api/v1/sync/events", {"events": [ev1]}, token=tok1)
        self.assertEqual(st_p1, 200)
        self.assertEqual(p1["acks"][0]["status"], "ACCEPTED")

        # Повторная отправка того же eventId (имитация обрыва Wi-Fi) -> DUPLICATE, количество не задваивается!
        st_dup_ev, p1_dup = self._json("POST", "/api/v1/sync/events", {"events": [ev1]}, token=tok1)
        self.assertEqual(st_dup_ev, 200)
        self.assertEqual(p1_dup["acks"][0]["status"], "DUPLICATE")
        sku1_line = next(l for l in p1_dup["updatedDocuments"][0]["lines"] if l["skuId"] == "SKU-001")
        self.assertEqual(sku1_line["actualQty"], 10.0)

        # 7. Кладовщик 2 в оффлайне добирает остаток:
        #    - 10 шт SKU-001 через Keyboard Wedge (в сумме 10 + 10 = 20)
        #    - 2 шт SKU-002 через GS1 DataMatrix «Честный ЗНАК»
        #    - 7 шт SKU-NEW-9 через ручной ввод (перебор 7 > 5 -> CONFLICT_OVER_RECEIPT!)
        gs = "\u001D"
        batch_u2 = [
            {"eventId": str(uuid.uuid4()), "docId": doc_id, "rawBarcode": "4607001234567", "qtyDelta": 10.0, "source": "KEYBOARD_WEDGE"},
            {"eventId": str(uuid.uuid4()), "docId": doc_id, "rawBarcode": f"]d2010460700987654321SN001{gs}91EE06", "source": "BROADCAST_INTENT"},
            {"eventId": str(uuid.uuid4()), "docId": doc_id, "rawBarcode": f"]d2010460700987654321SN002{gs}91EE06", "source": "BROADCAST_INTENT"},
            {"eventId": str(uuid.uuid4()), "docId": doc_id, "rawBarcode": "ART-9009", "qtyDelta": 7.0, "source": "MANUAL_INPUT"},
        ]
        st_p2, p2 = self._json("POST", "/api/v1/sync/events", {"events": batch_u2}, token=tok2)
        self.assertEqual(st_p2, 200)
        self.assertEqual(
            [a["status"] for a in p2["acks"]],
            ["ACCEPTED", "ACCEPTED", "ACCEPTED", "CONFLICT_OVER_RECEIPT"],
        )

        # 8. Попытка закрыть документ с неразрешённым перебором -> 409
        st_c_fail, c_fail = self._json("POST", f"/api/v1/docs/{doc_id}/complete", {"acceptDiscrepancies": False}, token=tok2)
        self.assertEqual(st_c_fail, 409)
        self.assertEqual(c_fail["code"], "DISCREPANCIES_REQUIRE_CONFIRMATION")

        # 9. Корректируем перебор отрицательным событием (−2 шт) -> конфликт снимается!
        st_fix, fix_res = self._json(
            "POST",
            "/api/v1/sync/events",
            {"events": [{"eventId": str(uuid.uuid4()), "docId": doc_id, "rawBarcode": "4607009990009", "qtyDelta": -2.0, "source": "MANUAL_INPUT"}]},
            token=tok2,
        )
        self.assertEqual(st_fix, 200)
        self.assertEqual(fix_res["acks"][0]["status"], "ACCEPTED")

        # 10. Теперь строгое завершение проходит -> 200 OK + комит в 1С с обоими кладовщиками!
        st_done, done = self._json(
            "POST",
            f"/api/v1/docs/{doc_id}/complete",
            {"acceptDiscrepancies": False, "comment": "Принято полностью двумя кладовщиками"},
            token=tok2,
        )
        self.assertEqual(st_done, 200)
        self.assertEqual(done["status"], "COMPLETED")
        self.assertTrue(done["external1cDocRef"].startswith("1C-ПР-E2E-100"))
        self.assertEqual(set(done["onecCommitPayload"]["participants"]), {"1C-OP1", "1C-OP2"})

        # 11. Запоздавший оффлайн-скан после закрытия документа -> QUARANTINED_DOC_CLOSED (не потерян!)
        st_late, late = self._json(
            "POST",
            "/api/v1/sync/events",
            {"events": [{"eventId": str(uuid.uuid4()), "docId": doc_id, "rawBarcode": "4607001234567", "source": "BROADCAST_INTENT"}]},
            token=tok1,
        )
        self.assertEqual(st_late, 200)
        self.assertEqual(late["acks"][0]["status"], "QUARANTINED_DOC_CLOSED")
        self.assertEqual(late["updatedDocuments"][0]["quarantinedCount"], 1)

        # 12. Проверяем дельта-синк с cursor1 -> вернул обновлённый документ
        st_delta, delta = self._json("GET", f"/api/v1/sync/delta?warehouseId=MAIN-WH-01&sinceCursor={cursor1}", token=tok1)
        self.assertEqual(st_delta, 200)
        self.assertGreater(delta["cursor"], cursor1)
        self.assertTrue(any(d["docId"] == doc_id and d["status"] == "COMPLETED" for d in delta["documents"]))

    def test_stale_remainder_cannot_create_surplus(self) -> None:
        _, login = self._json("POST", "/api/v1/auth/badge-login", {
            "badgeCode": "EMP-00001", "pin": "1234", "deviceId": "TSD-01",
        })
        status, doc = self._json("POST", "/api/v1/admin/documents/import", {
            "docNumber": "REMAINDER-TEST", "docType": "RECEIVING", "allowOverReceipt": True,
            "lines": [{"lineId": "A", "skuId": "SKU-001", "plannedQty": 5}],
        })
        self.assertEqual(status, 201)

        def submit(quantity: float, remainder: bool) -> tuple[str, float]:
            event = {"eventId": str(uuid.uuid4()), "docId": doc["docId"], "lineId": "A",
                     "skuId": "SKU-001", "rawBarcode": "4607001234567", "qtyDelta": quantity,
                     "source": "MANUAL_INPUT", "fillRemaining": remainder}
            code, response = self._json("POST", "/api/v1/sync/events", {"events": [event]},
                                        token=login["accessToken"])
            self.assertEqual(code, 200)
            return response["acks"][0]["status"], response["updatedDocuments"][0]["lines"][0]["actualQty"]

        self.assertEqual(submit(1, False), ("ACCEPTED", 1))
        self.assertEqual(submit(4, True), ("ACCEPTED", 5))
        self.assertEqual(submit(4, True), ("CONFLICT_OVER_RECEIPT", 5))
        self.assertEqual(submit(1, False), ("ACCEPTED", 6))

    def test_receipt_scan_preserves_selected_plan_line_and_lot(self) -> None:
        _, login = self._json("POST", "/api/v1/auth/badge-login",
                              {"badgeCode": "EMP-00001", "pin": "1234", "deviceId": "TSD-01"})
        status, doc = self._json("POST", "/api/v1/admin/documents/import", {
            "docNumber": "PLAN-TEST", "docType": "RECEIVING",
            "lines": [{"lineId": key, "skuId": "SKU-001", "plannedQty": 3, "plannedBatchNumber": "BATCH-" + key}
                      for key in ("A", "B")],
        })
        self.assertEqual(status, 201)
        event = {"eventId": str(uuid.uuid4()), "docId": doc["docId"], "skuId": "SKU-001",
                 "qtyDelta": 1, "rawBarcode": "4607001234567"}
        def push(payload: dict) -> dict:
            status, body = self._json("POST", "/api/v1/sync/events", {"events": [payload]},
                                      token=login["accessToken"])
            self.assertEqual(status, 200)
            return body
        self.assertEqual(push(event)["acks"][0]["status"], "REJECTED")
        event["lineId"] = "B"
        confirmed = push(event)
        self.assertEqual(confirmed["acks"][0]["status"], "ACCEPTED")
        self.assertEqual(push(event)["acks"][0]["status"], "DUPLICATE")
        first, second = confirmed["updatedDocuments"][0]["lines"]
        self.assertEqual((first["actualQty"], first["seriesBreakdown"]), (0, []))
        self.assertEqual((second["lineId"], second["actualQty"]), ("B", 1))
        self.assertEqual(second["seriesBreakdown"][0]["batchNumber"], "BATCH-B")

    def test_05_characteristics_packages_series_duplicate_cis_pallets_and_stale_guard(self) -> None:
        _, auth1 = self._json("POST", "/api/v1/auth/badge-login", {"badgeCode": "EMP-00001", "pin": "1234", "deviceId": "TSD-01"})
        _, auth2 = self._json("POST", "/api/v1/auth/badge-login", {"badgeCode": "EMP-00002", "pin": "1234", "deviceId": "TSD-02"})
        tok1, tok2 = auth1["accessToken"], auth2["accessToken"]
        op2_id = auth2["operator"]["operatorId"]

        # Загружаем приёмку с характеристиками одного SKU, товаром с политикой серий и маркируемым товаром
        st_doc, doc = self._json(
            "POST",
            "/api/v1/admin/receiving/import",
            {
                "docNumber": "ПР-V2-001",
                "counterpartyName": "ООО СложнаяНоменклатура",
                "allowUnexpectedSku": True,
                "allowOverReceipt": False,
                "lines": [
                    {"lineId": "L1", "skuId": "SKU-001", "characteristicId": "CHAR-M8-40", "plannedQty": 5},
                    {"lineId": "L2", "skuId": "SKU-001", "characteristicId": "CHAR-M8-60", "plannedQty": 3},
                    {"lineId": "L3", "skuId": "SKU-007", "plannedQty": 14},  # Клей: REQUIRED_BATCH_AND_EXPIRY
                    {"lineId": "L4", "skuId": "SKU-002", "plannedQty": 1},   # Шуруповёрт: КИЗ
                ],
            },
        )
        self.assertEqual(st_doc, 201)
        doc_id = doc["docId"]

        # 1. Проверяем, что bootstrap отдаёт характеристики и упаковки
        _, boot = self._json("GET", "/api/v1/sync/bootstrap?warehouseId=MAIN-WH-01", token=tok1)
        self.assertTrue(any(c["characteristicId"] == "CHAR-M8-60" for c in boot["characteristics"]))
        self.assertTrue(any(p["packageId"] == "PKG-GLUE-12" and p["multiplier"] == 12.0 for p in boot["packages"]))

        # 2. Оба оператора входят в совместную приёмку
        self._json("POST", f"/api/v1/docs/{doc_id}/join", {}, token=tok1)
        self._json("POST", f"/api/v1/docs/{doc_id}/join", {}, token=tok2)

        # 3. Характеристики: разные характеристики SKU-001 ложатся в разные строки и разные палеты
        st_ch, ch_res = self._json(
            "POST",
            "/api/v1/sync/events",
            {
                "events": [
                    {
                        "eventId": str(uuid.uuid4()),
                        "docId": doc_id,
                        "skuId": "SKU-001",
                        "characteristicId": "CHAR-M8-40",
                        "rawBarcode": "4607001234567",
                        "qtyDelta": 5.0,
                        "containerId": "PALLET-01",
                        "source": "BROADCAST_INTENT",
                    },
                    {
                        "eventId": str(uuid.uuid4()),
                        "docId": doc_id,
                        "rawBarcode": "4607001234581",  # ШК привязан к CHAR-M8-60!
                        "qtyDelta": 3.0,
                        "containerId": "PALLET-02",
                        "source": "BROADCAST_INTENT",
                    },
                ]
            },
            token=tok1,
        )
        self.assertEqual(st_ch, 200)
        self.assertEqual([a["status"] for a in ch_res["acks"]], ["ACCEPTED", "ACCEPTED"])

        # 4. Серии и упаковки: скан клея SKU-007 БЕЗ партии/срока отклоняется (SERIES_REQUIRED)
        st_no_ser, no_ser = self._json(
            "POST",
            "/api/v1/sync/events",
            {
                "events": [
                    {"eventId": str(uuid.uuid4()), "docId": doc_id, "rawBarcode": "4607007770001", "source": "BROADCAST_INTENT"}
                ]
            },
            token=tok1,
        )
        self.assertEqual(st_no_ser, 200)
        self.assertEqual(no_ser["acks"][0]["status"], "REJECTED")
        self.assertIn("SERIES_REQUIRED", no_ser["acks"][0]["message"])

        # Принимаем 1 коробку (PKG-GLUE-12 -> x12) партии B1 + 2 тубы через GS1-128 партии B2
        st_ser, ser_res = self._json(
            "POST",
            "/api/v1/sync/events",
            {
                "events": [
                    {
                        "eventId": str(uuid.uuid4()),
                        "docId": doc_id,
                        "rawBarcode": "4607007770001",
                        "packageId": "PKG-GLUE-12",
                        "packageQty": 1.0,
                        "batchNumber": "B-2026-11",
                        "expiryDate": "2027-06-01",
                        "containerId": "PALLET-01",
                        "source": "MANUAL_INPUT",
                    },
                    {
                        "eventId": str(uuid.uuid4()),
                        "docId": doc_id,
                        "rawBarcode": "]C101046070077700011727100110B-2026-12",
                        "qtyDelta": 2.0,
                        "containerId": "PALLET-02",
                        "source": "BROADCAST_INTENT",
                    },
                ]
            },
            token=tok2,
        )
        self.assertEqual(st_ser, 200)
        self.assertEqual([a["status"] for a in ser_res["acks"]], ["ACCEPTED", "ACCEPTED"])

        # 5. Защита от дублей КИЗ («Честный ЗНАК») в оффлайне двумя операторами
        gs = "\u001D"
        same_cis_bc = f"]d2010460700987654321SAME-CIS-99{gs}91EE06"
        _, cis1 = self._json(
            "POST",
            "/api/v1/sync/events",
            {"events": [{"eventId": str(uuid.uuid4()), "docId": doc_id, "rawBarcode": same_cis_bc, "source": "BROADCAST_INTENT"}]},
            token=tok1,
        )
        _, cis2 = self._json(
            "POST",
            "/api/v1/sync/events",
            {"events": [{"eventId": str(uuid.uuid4()), "docId": doc_id, "rawBarcode": same_cis_bc, "source": "BROADCAST_INTENT"}]},
            token=tok2,
        )
        self.assertEqual(cis1["acks"][0]["status"], "ACCEPTED")
        self.assertEqual(cis2["acks"][0]["status"], "DUPLICATE_CIS")

        # 6. Имитируем, что Оператор 2 ушёл в оффлайн 10 минут назад -> попытка закрытия выдаёт 409 STALE_PARTICIPANTS_WARNING
        self.server.store.touch_operator_presence(op2_id, doc_id=doc_id, timestamp_iso="2020-01-01T00:00:00Z")
        st_stale, stale_err = self._json("POST", f"/api/v1/docs/{doc_id}/complete", {}, token=tok1)
        self.assertEqual(st_stale, 409)
        self.assertEqual(stale_err["code"], "STALE_PARTICIPANTS_WARNING")
        self.assertEqual(stale_err["details"]["staleParticipants"][0]["operatorId"], op2_id)

        # 7. Принудительное закрытие старшим смены проходит и пишет серии, упаковки, характеристики и палеты в 1С-комит!
        st_ok, done = self._json(
            "POST",
            f"/api/v1/docs/{doc_id}/complete",
            {"forceWithStaleParticipants": True, "comment": "Оператор 2 подтвердил отсутствие хвостов"},
            token=tok1,
        )
        self.assertEqual(st_ok, 200)
        commit_lines = done["onecCommitPayload"]["lines"]
        glue_line = next(l for l in commit_lines if l["skuId"] == "SKU-007")
        self.assertEqual(glue_line["actualQty"], 14.0)
        self.assertEqual(len(glue_line["seriesBreakdown"]), 2)
        self.assertEqual(glue_line["containerBreakdown"], {"PALLET-01": 12.0, "PALLET-02": 2.0})
        self.assertEqual(glue_line["packageBreakdown"][0]["packageId"], "PKG-GLUE-12")
        drill_line = next(l for l in commit_lines if l["skuId"] == "SKU-002")
        self.assertEqual(drill_line["actualQty"], 1.0)
        self.assertEqual(drill_line["markingCodes"], ["SAME-CIS-99"])

    def test_06_onec_bidirectional_sync_media_retry_and_device_logs(self) -> None:
        from mock_onec import MockOneCServer

        # 1. Поднимаем локальный Mock 1C на свободном порту и подключаем BFF с onec_url
        onec = MockOneCServer("127.0.0.1", 0)
        onec_port = onec.server_address[1]
        onec_thread = threading.Thread(target=onec.serve_forever, daemon=True)
        onec_thread.start()

        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            cfg = BffConfig(
                host="127.0.0.1",
                port=0,
                db_path=root / "sync.db",
                media_dir=root / "media",
                static_dir=Path(__file__).resolve().parent.parent / "static",
                default_device_token="SYNC-DEV-TOK",
                onec_url=f"http://127.0.0.1:{onec_port}/hs/tsd/v1",
                onec_poll_sec=300,  # в тесте вызываем sync-now явно для детерминизма
            )
            bff = WarehouseBffServer(cfg, seed_demo=True)
            bff_port = bff.server_address[1]
            bff_thread = threading.Thread(target=bff.serve_forever, daemon=True)
            bff_thread.start()
            base = f"http://127.0.0.1:{bff_port}"

            def call(method: str, path: str, body: dict | None = None, token: str | None = None) -> tuple[int, dict]:
                hdrs = {"X-Device-Token": "SYNC-DEV-TOK"}
                if token:
                    hdrs["Authorization"] = f"Bearer {token}"
                data = None
                if body is not None:
                    hdrs["Content-Type"] = "application/json"
                    data = json.dumps(body).encode("utf-8")
                req = urllib.request.Request(f"{base}{path}", data=data, headers=hdrs, method=method)
                try:
                    with urllib.request.urlopen(req, timeout=10) as r:
                        raw = r.read()
                        return r.status, json.loads(raw.decode("utf-8")) if raw else {}
                except urllib.error.HTTPError as e:
                    raw = e.read()
                    return e.code, json.loads(raw.decode("utf-8")) if raw else {}

            try:
                # 2. Запускаем pull из Mock 1C (фоновый воркер или ручной sync-now уже забрали пакет)
                st_sync, _ = call("POST", "/api/v1/admin/onec/sync-now", {})
                self.assertEqual(st_sync, 200)
                self.assertEqual(len(onec.acked_batches), 1)
                _, prods = call("GET", "/api/v1/admin/products")
                self.assertTrue(any(p["skuId"] == "SKU-1C-500" for p in prods["products"]))
                _, docs = call("GET", "/api/v1/admin/documents")
                self.assertTrue(any(d["docId"] == "DOC-1C-ORDER-500" for d in docs["documents"]))

                # Проверяем, что фото из 1С сконвертировано в WebP и отдаётся ТСД
                with urllib.request.urlopen(f"{base}/api/v1/media/SKU-1C-500/thumb.webp", timeout=5) as r:
                    webp = r.read()
                    self.assertEqual(webp[:4], b"RIFF")
                    self.assertEqual(webp[8:12], b"WEBP")

                # 3. Кладовщик принимает приёмку из 1С
                _, auth = call("POST", "/api/v1/auth/badge-login", {"badgeCode": "EMP-00001", "pin": "1234", "deviceId": "TSD-01"})
                tok = auth["accessToken"]
                st_ev, ev_res = call(
                    "POST",
                    "/api/v1/sync/events",
                    {
                        "events": [
                            {
                                "eventId": str(uuid.uuid4()),
                                "docId": "DOC-1C-ORDER-500",
                                "rawBarcode": "4607111500001",
                                "qtyDelta": 3.0,
                                "source": "BROADCAST_INTENT",
                            }
                        ]
                    },
                    token=tok,
                )
                self.assertEqual(st_ev, 200)
                self.assertEqual(ev_res["acks"][0]["status"], "ACCEPTED")

                # 4. Имитируем временную недоступность 1С перед завершением приёмки
                onec.shutdown()
                onec.server_close()
                onec_thread.join(timeout=3)

                st_comp, comp_res = call("POST", "/api/v1/docs/DOC-1C-ORDER-500/complete", {"comment": "Оффлайн 1С тест"}, token=tok)
                self.assertEqual(st_comp, 200)
                self.assertEqual(comp_res["onecDelivery"]["failed"], 1)
                _, commits_failed = call("GET", "/api/v1/admin/onec-commits")
                self.assertEqual(commits_failed["commits"][0]["delivery_status"], "FAILED_RETRY")

                # 5. Поднимаем 1С обратно на том же порту -> retry-доставка досылает комит -> DELIVERED!
                onec2 = MockOneCServer("127.0.0.1", onec_port)
                onec2_thread = threading.Thread(target=onec2.serve_forever, daemon=True)
                onec2_thread.start()
                try:
                    st_retry, retry_res = call("POST", "/api/v1/admin/onec/sync-now", {})
                    self.assertEqual(st_retry, 200)
                    self.assertEqual(retry_res["delivered"], 1)
                    self.assertEqual(len(onec2.committed_by_id), 1)
                    _, commits_ok = call("GET", "/api/v1/admin/onec-commits")
                    self.assertEqual(commits_ok["commits"][0]["delivery_status"], "DELIVERED")
                    self.assertIn("1C-ПриходныйОрдер-ПР-1С-000500", commits_ok["commits"][0]["external_1c_ref"])
                finally:
                    onec2.shutdown()
                    onec2.server_close()
                    onec2_thread.join(timeout=3)

                # 6. Проверяем загрузку диагностических логов ТСД
                st_log, _ = call("POST", "/api/v1/diagnostics/logs", {"operatorId": "OP-1", "appVersion": "0.2.0", "logText": "[SCAN] OK 4607111500001"})
                self.assertEqual(st_log, 201)
                _, logs_list = call("GET", "/api/v1/admin/diagnostics/logs")
                self.assertEqual(len(logs_list["logs"]), 1)
                self.assertIn("4607111500001", logs_list["logs"][0]["log_text"])
            finally:
                bff.shutdown()
                bff.server_close()
                bff_thread.join(timeout=3)

    def test_07_shipping_fefo_cell_check_shortage_transfer_and_lookup(self) -> None:
        _, auth = self._json("POST", "/api/v1/auth/badge-login", {"badgeCode": "EMP-00001", "pin": "1234", "deviceId": "TSD-01"})
        tok = auth["accessToken"]

        # 1. Импортируем отгрузку со строгим контролем ячейки и FEFO (строки специально вперемешку -> автосортировка маршрута!)
        st_doc, doc = self._json(
            "POST",
            "/api/v1/admin/documents/import",
            {
                "docNumber": "ОТГ-E2E-001",
                "docType": "SHIPPING",
                "counterpartyName": "ООО Клиент-FEFO",
                "allowUnexpectedSku": False,
                "requireCellScan": True,
                "lines": [
                    {"lineId": "SH-2", "skuId": "SKU-007", "expectedCellId": "C-02-04-02", "expectedExpiryDate": "2027-06-01", "plannedQty": 4.0},
                    {"lineId": "SH-1", "skuId": "SKU-001", "expectedCellId": "A-01-02-01", "plannedQty": 5.0},
                ],
            },
        )
        self.assertEqual(st_doc, 201)
        doc_id = doc["docId"]
        # Проверяем автоматическую сортировку маршрута обхода ячеек: A-01-02-01 раньше C-02-04-02
        self.assertEqual([l["expectedCellId"] for l in doc["lines"]], ["A-01-02-01", "C-02-04-02"])

        # 2. Скан из неверной ячейки -> REJECTED (WRONG_CELL)
        st_wc, wc = self._json(
            "POST",
            "/api/v1/sync/events",
            {
                "events": [
                    {
                        "eventId": str(uuid.uuid4()),
                        "docId": doc_id,
                        "rawBarcode": "4607001234567",
                        "cellId": "Z-99-99-99",
                        "qtyDelta": 5.0,
                        "source": "BROADCAST_INTENT",
                    }
                ]
            },
            token=tok,
        )
        self.assertEqual(st_wc, 200)
        self.assertEqual(wc["acks"][0]["status"], "REJECTED")
        self.assertIn("WRONG_CELL", wc["acks"][0]["message"])

        # 3. Скан более свежей партии (нарушение FEFO: 2027-10-01 > 2027-06-01) -> CONFLICT_FEFO
        st_fefo, fefo = self._json(
            "POST",
            "/api/v1/sync/events",
            {
                "events": [
                    {
                        "eventId": str(uuid.uuid4()),
                        "docId": doc_id,
                        "rawBarcode": "4607007770001",
                        "cellId": "C-02-04-02",
                        "batchNumber": "B-FRESH",
                        "expiryDate": "2027-10-01",
                        "qtyDelta": 2.0,
                        "source": "BROADCAST_INTENT",
                    }
                ]
            },
            token=tok,
        )
        self.assertEqual(st_fefo, 200)
        self.assertEqual(fefo["acks"][0]["status"], "CONFLICT_FEFO")

        # 4. Отменяем свежую партию (−2) и отбираем правильную FEFO партию (2027-06-01) -> ACCEPTED
        st_ok, ok_res = self._json(
            "POST",
            "/api/v1/sync/events",
            {
                "events": [
                    {
                        "eventId": str(uuid.uuid4()),
                        "docId": doc_id,
                        "rawBarcode": "4607007770001",
                        "cellId": "C-02-04-02",
                        "qtyDelta": -2.0,
                        "source": "MANUAL_INPUT",
                    },
                    {
                        "eventId": str(uuid.uuid4()),
                        "docId": doc_id,
                        "rawBarcode": "4607007770001",
                        "cellId": "C-02-04-02",
                        "batchNumber": "B-2026-11",
                        "expiryDate": "2027-06-01",
                        "qtyDelta": 4.0,
                        "source": "BROADCAST_INTENT",
                    },
                ]
            },
            token=tok,
        )
        self.assertEqual(st_ok, 200)
        self.assertEqual([a["status"] for a in ok_res["acks"]], ["ACCEPTED", "ACCEPTED"])

        # 5. По первой строке (SH-1) сообщаем «Пустая ячейка / Недостача»
        st_sh, sh_doc = self._json(
            "POST",
            f"/api/v1/docs/{doc_id}/lines/SH-1/report-shortage",
            {"comment": "Ячейка A-01-02-01 пуста"},
            token=tok,
        )
        self.assertEqual(st_sh, 200)
        sh1 = next(l for l in sh_doc["lines"] if l["lineId"] == "SH-1")
        self.assertTrue(sh1["shortageReported"])
        self.assertEqual(sh1["conflictState"], "CELL_SHORTAGE")

        # 6. Завершаем отгрузку с подтверждением расхождения (частичная отгрузка)
        st_done, done = self._json(
            "POST",
            f"/api/v1/docs/{doc_id}/complete",
            {"acceptDiscrepancies": True, "comment": "Частичная отгрузка из-за пустой ячейки"},
            token=tok,
        )
        self.assertEqual(st_done, 200)
        self.assertEqual(done["onecCommitPayload"]["docType"], "SHIPPING")

        # 7. Перемещение товара между ячейками + Инфо-экран Lookup по товару и по ячейке
        st_tr, tr = self._json(
            "POST",
            "/api/v1/ops/transfer",
            {"fromCell": "A-01-02-01", "toCell": "B-03-01-04", "rawBarcode": "4607001234567", "qty": 15.0},
            token=tok,
        )
        self.assertEqual(st_tr, 200)
        self.assertEqual(tr["fromCellRemaining"], 35.0)
        self.assertEqual(tr["toCellQty"], 15.0)

        st_lk_prod, lk_prod = self._json("GET", "/api/v1/lookup?code=4607001234567", token=tok)
        self.assertEqual(st_lk_prod, 200)
        self.assertEqual(lk_prod["type"], "PRODUCT")
        self.assertEqual(lk_prod["totalQty"], 50.0)
        self.assertEqual(len(lk_prod["stockByCell"]), 2)

        st_lk_cell, lk_cell = self._json("GET", "/api/v1/lookup?code=B-03-01-04", token=tok)
        self.assertEqual(st_lk_cell, 200)
        self.assertEqual(lk_cell["type"], "CELL")
        self.assertTrue(any(i["skuId"] == "SKU-001" and i["qty"] == 15.0 for i in lk_cell["items"]))

    def test_08_blind_inventory_recount_and_zpl_network_print(self) -> None:
        import socket

        # Два разных сотрудника: оператор 1 (Иванов) и оператор 2 (Петров)
        _, auth1 = self._json("POST", "/api/v1/auth/badge-login", {"badgeCode": "EMP-00001", "pin": "1234", "deviceId": "TSD-01"})
        tok1 = auth1["accessToken"]
        op1_id = auth1["operator"]["operatorId"]
        _, auth2 = self._json("POST", "/api/v1/auth/badge-login", {"badgeCode": "EMP-00002", "pin": "1234", "deviceId": "TSD-01"})
        tok2 = auth2["accessToken"]
        op2_id = auth2["operator"]["operatorId"]

        # 1. Импортируем слепую инвентаризацию (blindCount=True)
        st_imp, inv = self._json(
            "POST",
            "/api/v1/admin/documents/import",
            {
                "docNumber": "ИНВ-E2E-001",
                "docType": "INVENTORY",
                "counterpartyName": "Инвентаризация зоны A",
                "blindCount": True,
                "lines": [
                    {"lineId": "INV-L1", "skuId": "SKU-001", "expectedCellId": "A-01-02-01", "plannedQty": 20.0},
                    {"lineId": "INV-L2", "skuId": "SKU-003", "expectedCellId": "C-02-04-02", "plannedQty": 12.0},
                ],
            },
        )
        self.assertEqual(st_imp, 201)
        doc_id = inv["docId"]

        # 2. Админка видит реальный план (20.0), а ТСД получает plannedQty=None и plannedQtyHidden=True
        _, admin_docs = self._json("GET", "/api/v1/admin/documents")
        adm_inv = next(d for d in admin_docs["documents"] if d["docId"] == doc_id)
        self.assertEqual(adm_inv["lines"][0]["plannedQty"], 20.0)
        self.assertFalse(adm_inv["lines"][0]["plannedQtyHidden"])

        st_tsd_doc, tsd_inv = self._json("GET", f"/api/v1/docs/{doc_id}", token=tok1)
        self.assertEqual(st_tsd_doc, 200)
        self.assertTrue(tsd_inv["blindCount"])
        self.assertIsNone(tsd_inv["lines"][0]["plannedQty"])
        self.assertTrue(tsd_inv["lines"][0]["plannedQtyHidden"])

        st_delta, delta = self._json("GET", "/api/v1/sync/delta?warehouseId=MAIN-WH-01&sinceCursor=0", token=tok1)
        self.assertEqual(st_delta, 200)
        delta_inv = next(d for d in delta["documents"] if d["docId"] == doc_id)
        self.assertIsNone(delta_inv["lines"][0]["plannedQty"])

        # 3. Оператор 1 считает SKU-001 = 18 (расхождение -2) и SKU-003 = 12 (совпадает)
        st_ev, ev_res = self._json(
            "POST",
            "/api/v1/sync/events",
            {
                "events": [
                    {
                        "eventId": str(uuid.uuid4()),
                        "docId": doc_id,
                        "rawBarcode": "4607001234567",
                        "qtyDelta": 18.0,
                        "source": "BROADCAST_INTENT",
                    },
                    {
                        "eventId": str(uuid.uuid4()),
                        "docId": doc_id,
                        "rawBarcode": "4607005551112",
                        "qtyDelta": 12.0,
                        "source": "BROADCAST_INTENT",
                    },
                ]
            },
            token=tok1,
        )
        self.assertEqual(st_ev, 200)
        self.assertEqual([a["status"] for a in ev_res["acks"]], ["ACCEPTED", "ACCEPTED"])

        # 4. Старший смены назначает контрольный пересчёт (Recount) строк с расхождениями
        st_req, req_doc = self._json("POST", f"/api/v1/docs/{doc_id}/request-recount", {})
        self.assertEqual(st_req, 200)
        self.assertEqual(req_doc["recountMarkedCount"], 1)
        l1_req = next(l for l in req_doc["lines"] if l["lineId"] == "INV-L1")
        l2_req = next(l for l in req_doc["lines"] if l["lineId"] == "INV-L2")
        self.assertTrue(l1_req["recountRequired"])
        self.assertFalse(l2_req["recountRequired"])

        # 5. Оператор 1 пытается сам пересчитать свою же строку -> 409 RECOUNT_SAME_OPERATOR
        st_same, same_err = self._json(
            "POST",
            f"/api/v1/docs/{doc_id}/lines/INV-L1/recount",
            {"countedQty": 19.0},
            token=tok1,
        )
        self.assertEqual(st_same, 409)
        self.assertEqual(same_err["code"], "RECOUNT_SAME_OPERATOR")

        # 6. Оператор 2 выполняет контрольный пересчёт -> фактическое кол-во = 19, флаг снят
        st_rc2, rc2_doc = self._json(
            "POST",
            f"/api/v1/docs/{doc_id}/lines/INV-L1/recount",
            {"countedQty": 19.0},
            token=tok2,
        )
        self.assertEqual(st_rc2, 200)
        l1_after = next(l for l in rc2_doc["lines"] if l["lineId"] == "INV-L1")
        self.assertFalse(l1_after["recountRequired"])
        self.assertEqual(l1_after["actualQty"], 19.0)
        self.assertEqual(l1_after["recountBy"], op2_id)
        self.assertNotEqual(op1_id, op2_id)

        # 7. Завершаем инвентаризацию и проверяем deltaQty (-1.0) и recountBy в комит-пакете 1С
        st_done, done = self._json(
            "POST",
            f"/api/v1/docs/{doc_id}/complete",
            {"acceptDiscrepancies": True, "comment": "Подтверждённая недостача 1 уп после Recount"},
            token=tok2,
        )
        self.assertEqual(st_done, 200)
        payload = done["onecCommitPayload"]
        self.assertEqual(payload["docType"], "INVENTORY")
        l1_commit = next(l for l in payload["lines"] if l["skuId"] == "SKU-001")
        self.assertEqual(l1_commit["deltaQty"], -1.0)
        self.assertEqual(l1_commit["recountBy"], op2_id)

        # 8. Проверка ZPL-печати: локальный TCP-слушатель имитирует сетевой принтер Zebra (RAW TCP 9100)
        received_chunks: list[bytes] = []
        srv_sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv_sock.bind(("127.0.0.1", 0))
        srv_sock.listen(1)
        printer_port = srv_sock.getsockname()[1]

        def _printer_listener() -> None:
            try:
                srv_sock.settimeout(5.0)
                conn, _ = srv_sock.accept()
                with conn:
                    while True:
                        chunk = conn.recv(4096)
                        if not chunk:
                            break
                        received_chunks.append(chunk)
            finally:
                srv_sock.close()

        t_printer = threading.Thread(target=_printer_listener, daemon=True)
        t_printer.start()

        st_prt_tcp, prt_tcp = self._json(
            "POST",
            "/api/v1/print/label",
            {
                "labelType": "PRODUCT",
                "skuId": "SKU-001",
                "batchNumber": "B-2026-11",
                "expiryDate": "2027-06-01",
                "copies": 2,
                "printerHost": "127.0.0.1",
                "printerPort": printer_port,
            },
            token=tok1,
        )
        t_printer.join(timeout=3)
        self.assertEqual(st_prt_tcp, 200)
        self.assertEqual(prt_tcp["mode"], "SENT_TCP")
        raw_zpl_received = b"".join(received_chunks).decode("utf-8")
        self.assertTrue(raw_zpl_received.startswith("^XA"))
        self.assertIn("^CI28", raw_zpl_received)
        self.assertIn("^PQ2", raw_zpl_received)
        self.assertIn("^XZ", raw_zpl_received)

        # 9. Проверка CLIENT_ZPL режима для мобильного Bluetooth-принтера (этикетка палеты)
        st_prt_bt, prt_bt = self._json(
            "POST",
            "/api/v1/print/label",
            {
                "labelType": "PALLET",
                "containerId": "PALLET-99",
                "docNumber": "ИНВ-E2E-001",
                "counterparty": "Зона A",
                "copies": 1,
            },
            token=tok1,
        )
        self.assertEqual(st_prt_bt, 200)
        self.assertEqual(prt_bt["mode"], "CLIENT_ZPL")
        self.assertIn("PALLET-99", prt_bt["zpl"])
        self.assertIn("^BQN", prt_bt["zpl"])

        # 10. Проверяем, что оба задания печати попали в журнал print-jobs
        st_jobs, jobs = self._json("GET", "/api/v1/admin/print-jobs")
        self.assertEqual(st_jobs, 200)
        self.assertGreaterEqual(len(jobs["printJobs"]), 2)

    def test_09_rbac_multiwarehouse_metrics_readiness_and_hot_backup(self) -> None:
        import gzip
        import sqlite3
        from http.client import HTTPConnection
        from backup import run_hot_backup

        # 1. Проверка readiness-пробы /ready и Prometheus /metrics
        st_ready, ready = self._json("GET", "/ready")
        self.assertEqual(st_ready, 200)
        self.assertEqual(ready["status"], "ready")
        self.assertTrue(ready["dbOk"])
        self.assertTrue(ready["mediaOk"])

        st_met, met_hdrs, met_bytes = self._req("GET", "/metrics")
        self.assertEqual(st_met, 200)
        hdrs_lower = {k.lower(): v for k, v in met_hdrs.items()}
        self.assertIn("text/plain", hdrs_lower.get("content-type", ""))
        self.assertTrue(bool(hdrs_lower.get("x-request-id")))
        met_text = met_bytes.decode("utf-8")
        self.assertIn("warehouse_http_requests_total", met_text)
        self.assertIn("warehouse_documents_by_status", met_text)
        self.assertIn("warehouse_scan_events_total", met_text)

        # 2. Мультисклад: создаём второй склад WH-SOUTH-02 и проверяем изоляцию документов
        st_wh, wh = self._json(
            "POST",
            "/api/v1/admin/warehouses",
            {"warehouseId": "WH-SOUTH-02", "name": "Южный склад"},
        )
        self.assertEqual(st_wh, 201)
        self.assertEqual(wh["warehouseId"], "WH-SOUTH-02")

        st_d2, doc_south = self._json(
            "POST",
            "/api/v1/admin/documents/import",
            {
                "docNumber": "ПР-SOUTH-001",
                "warehouseId": "WH-SOUTH-02",
                "counterpartyName": "ЮгПоставка",
                "lines": [{"lineId": "SL-1", "skuId": "SKU-001", "plannedQty": 5.0}],
            },
        )
        self.assertEqual(st_d2, 201)

        _, south_docs = self._json("GET", "/api/v1/admin/documents?warehouseId=WH-SOUTH-02")
        self.assertEqual([d["docNumber"] for d in south_docs["documents"]], ["ПР-SOUTH-001"])
        _, main_docs = self._json("GET", "/api/v1/admin/documents?warehouseId=MAIN-WH-01")
        self.assertTrue(all(d["docNumber"] != "ПР-SOUTH-001" for d in main_docs["documents"]))

        # 3. RBAC: оператор с ролью PICKER не может закрыть документ с расхождениями (403 FORBIDDEN_ROLE)
        st_pk, _ = self._json(
            "POST",
            "/api/v1/admin/operators",
            {"displayName": "Комплектовщик Тест", "role": "PICKER", "badgeCode": "EMP-PICK-01", "pin": "1234"},
        )
        self.assertEqual(st_pk, 201)
        _, auth_picker = self._json("POST", "/api/v1/auth/badge-login", {"badgeCode": "EMP-PICK-01", "pin": "1234", "deviceId": "TSD-01"})
        tok_picker = auth_picker["accessToken"]

        st_forb, forb = self._json(
            "POST",
            f"/api/v1/docs/{doc_south['docId']}/complete",
            {"acceptDiscrepancies": True, "comment": "Попытка PICKER закрыть расхождения"},
            token=tok_picker,
        )
        self.assertEqual(st_forb, 403)
        self.assertEqual(forb["code"], "FORBIDDEN_ROLE")

        # А SHIFT_LEAD (EMP-00001) имеет право подтвердить расхождения -> 200
        _, auth_lead = self._json("POST", "/api/v1/auth/badge-login", {"badgeCode": "EMP-00001", "pin": "1234", "deviceId": "TSD-01"})
        st_ok, _ = self._json(
            "POST",
            f"/api/v1/docs/{doc_south['docId']}/complete",
            {"acceptDiscrepancies": True, "comment": "Одобрено старшим смены"},
            token=auth_lead["accessToken"],
        )
        self.assertEqual(st_ok, 200)

        # 4. Защита /api/v1/admin/* ключом BFF_ADMIN_API_KEY
        with tempfile.TemporaryDirectory(prefix="bff_admin_key_") as sec_dir:
            sec_path = Path(sec_dir)
            sec_cfg = BffConfig(
                host="127.0.0.1",
                port=0,
                db_path=sec_path / "sec.db",
                media_dir=sec_path / "media",
                admin_api_key="SUPER-SECRET-ADMIN-KEY",
            )
            sec_srv = WarehouseBffServer(sec_cfg, seed_demo=True)
            sec_thread = threading.Thread(target=sec_srv.serve_forever, daemon=True)
            sec_thread.start()
            sec_port = sec_srv.server_address[1]
            try:
                conn_sec = HTTPConnection("127.0.0.1", sec_port, timeout=5)
                try:
                    conn_sec.request("GET", "/api/v1/admin/overview")
                    r_denied = conn_sec.getresponse()
                    r_denied.read()
                    self.assertEqual(r_denied.status, 403)

                    conn_sec.request("GET", "/api/v1/admin/overview", headers={"X-Admin-Key": "SUPER-SECRET-ADMIN-KEY"})
                    r_ok = conn_sec.getresponse()
                    r_ok.read()
                    self.assertEqual(r_ok.status, 200)
                finally:
                    conn_sec.close()
            finally:
                sec_srv.shutdown()
                sec_srv.server_close()
                sec_thread.join(timeout=3)

        # 5. Горячий бэкап SQLite (backup.py) + проверка целостности распакованной копии
        backup_dir = Path(self.tmpdir.name) / "backups"
        bk_res = run_hot_backup(self.config.db_path, backup_dir, keep=5, compress=True)
        self.assertTrue(bk_res["integrityOk"])
        bk_file = Path(bk_res["backupFile"])
        self.assertTrue(bk_file.exists())
        restored_db = backup_dir / "restored_check.sqlite"
        with gzip.open(bk_file, "rb") as f_in, restored_db.open("wb") as f_out:
            f_out.write(f_in.read())
        chk_conn = sqlite3.connect(str(restored_db))
        try:
            self.assertEqual(chk_conn.execute("PRAGMA integrity_check").fetchone()[0], "ok")
            wh_rows = chk_conn.execute("SELECT warehouse_id FROM warehouses").fetchall()
            self.assertTrue(any(r[0] == "WH-SOUTH-02" for r in wh_rows))
        finally:
            chk_conn.close()

    def test_ota_apk_publish_check_and_download(self) -> None:
        from http.client import HTTPConnection

        st0, meta0 = self._json("GET", "/api/v1/app/update")
        self.assertEqual(st0, 200)
        self.assertFalse(meta0["available"])

        # Загружаем тестовый APK-архив (ZIP signature PK\x03\x04)
        fake_apk = b"PK\x03\x04" + b"FAKE-WAREHOUSE-TSD-APK-PAYLOAD" * 64
        conn = HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            conn.request(
                "POST",
                "/api/v1/admin/app/upload?versionCode=6&versionName=0.6.0&releaseNotes=Urovo+OTA",
                body=fake_apk,
                headers={"Content-Type": "application/vnd.android.package-archive"},
            )
            resp = conn.getresponse()
            up_data = json.loads(resp.read().decode("utf-8"))
            self.assertEqual(resp.status, 201)
            self.assertTrue(up_data["available"])
            self.assertEqual(up_data["versionCode"], 6)
            self.assertEqual(up_data["versionName"], "0.6.0")
            self.assertEqual(up_data["sizeBytes"], len(fake_apk))

            # Проверяем GET /api/v1/app/update
            st1, meta1 = self._json("GET", "/api/v1/app/update")
            self.assertEqual(st1, 200)
            self.assertEqual(meta1["sha256"], up_data["sha256"])

            # Скачиваем APK и сверяем байты + X-Apk-Sha256
            conn.request("GET", "/api/v1/app/download")
            dl = conn.getresponse()
            dl_bytes = dl.read()
            self.assertEqual(dl.status, 200)
            self.assertEqual(dl_bytes, fake_apk)
            self.assertEqual(dl.getheader("X-Apk-Sha256"), up_data["sha256"])
        finally:
            conn.close()

    def test_free_offline_operations_draft_sync_and_review(self) -> None:
        st_l, login = self._json("POST", "/api/v1/auth/badge-login", {"badgeCode": "EMP-00001", "pin": "1234"})
        self.assertEqual(st_l, 200)
        tok = login["accessToken"]

        op_uuid = str(uuid.uuid4())
        payload = {
            "operations": [
                {
                    "clientOpId": op_uuid,
                    "opType": "WRITE_OFF",
                    "sectionCode": "ZONE-A-01",
                    "reason": "Бой / повреждение упаковки",
                    "comment": "Обнаружено при оффлайн-обходе",
                    "items": [
                        {"skuId": "SKU-001", "barcode": "4607001234567", "qty": 2.0},
                    ],
                },
                {
                    "clientOpId": str(uuid.uuid4()),
                    "opType": "ADHOC_COUNT",
                    "sectionCode": "SHELF-B2",
                    "reason": "Выборочный пересчёт полки",
                    "items": [
                        {"skuId": "SKU-001", "barcode": "4607001234567", "qty": 15.0},
                    ],
                },
            ]
        }
        st_sync, res1 = self._json("POST", "/api/v1/free-ops/sync", payload, token=tok)
        self.assertEqual(st_sync, 200)
        self.assertEqual(res1["createdCount"], 2)
        self.assertEqual([a["status"] for a in res1["acks"]], ["ACCEPTED", "ACCEPTED"])

        # Повторная отправка того же clientOpId — идемпотентный DUPLICATE, не задваивает черновик
        st_dup, res_dup = self._json("POST", "/api/v1/free-ops/sync", {"operations": [payload["operations"][0]]}, token=tok)
        self.assertEqual(st_dup, 200)
        self.assertEqual(res_dup["createdCount"], 0)
        self.assertEqual(res_dup["acks"][0]["status"], "DUPLICATE")

        # Офис видит черновики в /api/v1/admin/free-ops и одобряет списание -> создаётся 1С-комит
        st_list, listed = self._json("GET", "/api/v1/admin/free-ops")
        self.assertEqual(st_list, 200)
        self.assertEqual(len(listed["drafts"]), 2)
        draft_id = res1["acks"][0]["draftId"]

        st_app, approved = self._json("POST", f"/api/v1/admin/free-ops/{draft_id}/approve", {"comment": "Согласовано"})
        self.assertEqual(st_app, 200)
        self.assertEqual(approved["status"], "APPROVED")
        self.assertTrue(approved["onecRef"].startswith("1C-WRITE_OFF-"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
