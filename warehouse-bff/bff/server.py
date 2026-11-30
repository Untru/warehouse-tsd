from __future__ import annotations

import base64
import gzip
import hmac
import json
import queue
import uuid
from datetime import datetime, timezone
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, unquote, urlparse

from .config import BffConfig
from .database import DomainError, WarehouseStore
from .importers import parse_receiving_csv
from .media import MediaStore
from .metrics import MetricsRegistry
from .onec_sync import OneCSyncWorker
from .ota import OtaReleaseStore
from .security import create_jwt, verify_jwt
from .sse import EventBroker
from .zpl import (
    build_pallet_label_zpl,
    build_product_label_zpl,
    build_shipping_box_label_zpl,
    send_zpl_tcp,
)


class WarehouseBffServer(ThreadingHTTPServer):
    allow_reuse_address = True

    def __init__(self, config: BffConfig, seed_demo: bool = True) -> None:
        self.config = config
        self.media = MediaStore(config.media_dir)
        self.ota = OtaReleaseStore(config.releases_dir)
        self.store = WarehouseStore(config.db_path, config.default_device_token, config.default_warehouse_id)
        if seed_demo:
            self.store.seed_if_empty(self.media)
        self.broker = EventBroker()
        self.metrics = MetricsRegistry()
        self.onec_sync = OneCSyncWorker(config, self.store, self.media, self.broker)
        super().__init__((config.host, config.port), BffRequestHandler)
        self.onec_sync.start()

    def server_close(self) -> None:
        self.onec_sync.stop()
        super().server_close()


class BffRequestHandler(BaseHTTPRequestHandler):
    server: WarehouseBffServer  # type: ignore[assignment]
    protocol_version = "HTTP/1.1"

    def log_message(self, format: str, *args: Any) -> None:
        if self.server.config.log_format == "json":
            rec = {
                "ts": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
                "client": self.address_string(),
                "msg": format % args,
            }
            print(json.dumps(rec, ensure_ascii=False))
        else:
            print(f"[BFF] {self.address_string()} - {format % args}")

    # --- Helpers ---

    def _read_body(self) -> bytes:
        length = int(self.headers.get("Content-Length", "0"))
        if length <= 0:
            return b""
        return self.rfile.read(length)

    def _read_json(self) -> dict[str, Any]:
        raw = self._read_body()
        if not raw:
            return {}
        try:
            data = json.loads(raw.decode("utf-8"))
            if not isinstance(data, dict):
                raise DomainError(400, "INVALID_JSON", "Ожидается JSON-объект")
            return data
        except json.JSONDecodeError as exc:
            raise DomainError(400, "INVALID_JSON", f"Некорректный JSON: {exc}") from exc

    def _send_json(self, status: int, payload: Any) -> None:
        raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        accept_enc = self.headers.get("Accept-Encoding", "")
        use_gzip = "gzip" in accept_enc and len(raw) > 1024
        body = gzip.compress(raw) if use_gzip else raw

        self.server.metrics.record_http(self.command, self.path, status)
        req_id = self.headers.get("X-Request-Id") or uuid.uuid4().hex[:12]

        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("X-Request-Id", req_id)
        if use_gzip:
            self.send_header("Content-Encoding", "gzip")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Headers", "Content-Type, Authorization, X-Device-Token, X-Operator-Token, X-Admin-Key")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, PATCH, PUT, DELETE, OPTIONS")
        self.end_headers()
        self.wfile.write(body)

    def _send_bytes(self, status: int, data: bytes, content_type: str, extra_headers: dict[str, str] | None = None) -> None:
        self.server.metrics.record_http(self.command, self.path, status)
        req_id = self.headers.get("X-Request-Id") or uuid.uuid4().hex[:12]
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("X-Request-Id", req_id)
        self.send_header("Access-Control-Allow-Origin", "*")
        for k, v in (extra_headers or {}).items():
            self.send_header(k, v)
        self.end_headers()
        if data:
            self.wfile.write(data)

    def _require_admin(self) -> None:
        """Если задан BFF_ADMIN_API_KEY, защищает /api/v1/admin/* ключом X-Admin-Key или JWT роли ADMIN/SHIFT_LEAD."""
        expected_key = self.server.config.admin_api_key
        if not expected_key:
            return
        provided_key = (self.headers.get("X-Admin-Key") or "").strip()
        if provided_key and hmac.compare_digest(provided_key, expected_key):
            return
        auth_header = self.headers.get("Authorization", "")
        if auth_header.startswith("Bearer "):
            claims = verify_jwt(auth_header[7:].strip(), self.server.config.jwt_secret)
            if claims and claims.get("type") == "access" and str(claims.get("role", "")).upper() in ("ADMIN", "SHIFT_LEAD"):
                return
        raise DomainError(403, "ADMIN_AUTH_REQUIRED", "Требуется заголовок X-Admin-Key или JWT с ролью ADMIN/SHIFT_LEAD")

    def _require_device(self) -> dict[str, Any]:
        token = self.headers.get("X-Device-Token")
        dev = self.server.store.verify_device_token(token)
        if not dev:
            raise DomainError(401, "INVALID_DEVICE_TOKEN", "Устройство не авторизовано (проверьте X-Device-Token)")
        return dev

    def _require_auth(self) -> tuple[dict[str, Any], dict[str, Any]]:
        device = self._require_device()
        auth_header = self.headers.get("Authorization", "")
        token = ""
        if auth_header.startswith("Bearer "):
            token = auth_header[7:].strip()
        if not token:
            token = (self.headers.get("X-Operator-Token") or "").strip()
        if not token:
            raise DomainError(401, "MISSING_TOKEN", "Требуется Bearer JWT токен оператора (или X-Operator-Token)")
        claims = verify_jwt(token, self.server.config.jwt_secret)
        if not claims or claims.get("type") != "access":
            raise DomainError(401, "INVALID_TOKEN", "Токен истёк или недействителен")
        operator = self.server.store.get_operator_by_id(str(claims.get("sub")))
        if not operator:
            raise DomainError(401, "OPERATOR_INACTIVE", "Оператор заблокирован или не найден")
        return device, operator

    def _serve_static_html(self, filename: str) -> None:
        path = self.server.config.static_dir / filename
        if not path.exists():
            self._send_json(404, {"code": "NOT_FOUND", "message": f"Файл {filename} не найден"})
            return
        self._send_bytes(200, path.read_bytes(), "text/html; charset=utf-8")

    # --- HTTP Verbs ---

    def do_OPTIONS(self) -> None:
        self.send_response(204)
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Headers", "Content-Type, Authorization, X-Device-Token, X-Operator-Token, X-Admin-Key")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, PATCH, PUT, DELETE, OPTIONS")
        self.send_header("Content-Length", "0")
        self.end_headers()

    def do_GET(self) -> None:
        try:
            self._route_get()
        except DomainError as err:
            self._send_json(err.status_code, {"code": err.code, "message": err.message, "details": err.details})
        except Exception as exc:
            self._send_json(500, {"code": "INTERNAL_ERROR", "message": str(exc)})

    def do_POST(self) -> None:
        try:
            self._route_post()
        except DomainError as err:
            self._send_json(err.status_code, {"code": err.code, "message": err.message, "details": err.details})
        except Exception as exc:
            self._send_json(500, {"code": "INTERNAL_ERROR", "message": str(exc)})

    def do_PATCH(self) -> None:
        try:
            self._route_patch()
        except DomainError as err:
            self._send_json(err.status_code, {"code": err.code, "message": err.message, "details": err.details})
        except Exception as exc:
            self._send_json(500, {"code": "INTERNAL_ERROR", "message": str(exc)})

    # --- Routing ---

    def _route_get(self) -> None:
        parsed = urlparse(self.path)
        path = parsed.path.rstrip("/") or "/"
        qs = parse_qs(parsed.query)

        if path == "/":
            self.send_response(302)
            self.send_header("Location", "/admin")
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        if path == "/admin":
            self._serve_static_html("admin.html")
            return
        if path == "/tsd":
            self._serve_static_html("tsd.html")
            return
        if parsed.path == "/concepts":
            self.send_response(302)
            self.send_header("Location", "/concepts/")
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        if path == "/concepts" or path.startswith("/concepts/"):
            concepts_dir = self.server.config.static_dir.parent.parent / "ui-concepts"
            rel = path[len("/concepts"):].lstrip("/") or "index.html"
            target = (concepts_dir / rel).resolve()
            if not str(target).startswith(str(concepts_dir.resolve())) or not target.is_file():
                self._send_json(404, {"code": "NOT_FOUND", "message": "Концепт не найден"})
                return
            ext = target.suffix.lower()
            ctype = {
                ".html": "text/html; charset=utf-8",
                ".jpg": "image/jpeg",
                ".jpeg": "image/jpeg",
                ".png": "image/png",
                ".webp": "image/webp",
                ".css": "text/css; charset=utf-8",
                ".js": "application/javascript; charset=utf-8",
            }.get(ext, "application/octet-stream")
            self._send_bytes(200, target.read_bytes(), ctype, {"Cache-Control": "public, max-age=3600"})
            return
        if path == "/health":
            self._send_json(200, {"status": "ok", "warehouseId": self.server.config.default_warehouse_id})
            return
        if path == "/ready":
            db_ok = self.server.store.check_ready()
            media_ok = self.server.config.media_dir.exists()
            warehouses = self.server.store.list_warehouses() if db_ok else []
            ready = db_ok and media_ok
            self._send_json(
                200 if ready else 503,
                {
                    "status": "ready" if ready else "degraded",
                    "dbOk": db_ok,
                    "mediaOk": media_ok,
                    "warehouses": len(warehouses),
                    "sseSubscribers": self.server.broker.subscriber_count(),
                },
            )
            return
        if path == "/metrics":
            stats = self.server.store.get_metrics_snapshot()
            prom = self.server.metrics.render_prometheus(stats, self.server.broker.subscriber_count())
            self._send_bytes(200, prom.encode("utf-8"), "text/plain; version=0.0.4; charset=utf-8")
            return
        if path == "/favicon.ico":
            self._send_bytes(204, b"", "image/x-icon")
            return

        # SSE real-time updates (Admin & Web TSD)
        if path == "/api/v1/events/stream":
            self._handle_sse_stream()
            return

        # OTA Android APK self-update endpoints (LAN / Wi-Fi distribution without MDM/Play Store)
        if path == "/api/v1/app/update":
            self._send_json(200, self.server.ota.get_latest_metadata())
            return

        if path == "/api/v1/app/download":
            meta = self.server.ota.get_latest_metadata()
            apk_path = self.server.ota.apk_path
            if not meta.get("available") or not apk_path.exists():
                self._send_json(404, {"code": "APK_NOT_PUBLISHED", "message": "Файл обновления APK ещё не загружен на сервер BFF"})
                return
            self.server.metrics.record_http(self.command, self.path, 200)
            req_id = self.headers.get("X-Request-Id") or uuid.uuid4().hex[:12]
            self.send_response(200)
            self.send_header("Content-Type", "application/vnd.android.package-archive")
            self.send_header("Content-Disposition", f'attachment; filename="warehouse-tsd-{meta["versionName"]}.apk"')
            self.send_header("Content-Length", str(apk_path.stat().st_size))
            self.send_header("X-Apk-Sha256", str(meta["sha256"]))
            self.send_header("X-Request-Id", req_id)
            self.send_header("Access-Control-Allow-Origin", "*")
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            with apk_path.open("rb") as f:
                while True:
                    chunk = f.read(65536)
                    if not chunk:
                        break
                    self.wfile.write(chunk)
            return

        # Media WebP endpoint (public/cached by hash + ETag for fast Coil & Browser loading)
        if path.startswith("/api/v1/media/"):
            parts = path.split("/")
            if len(parts) == 6:
                sku_id = unquote(parts[4])
                variant = parts[5]
                found = self.server.media.read_image(sku_id, variant)
                if not found:
                    self._send_json(404, {"code": "IMAGE_NOT_FOUND", "message": "Изображение товара не найдено"})
                    return
                img_bytes, etag = found
                if self.headers.get("If-None-Match") == etag:
                    self._send_bytes(304, b"", "image/webp", {"ETag": etag, "Cache-Control": "public, max-age=86400"})
                    return
                self._send_bytes(200, img_bytes, "image/webp", {"ETag": etag, "Cache-Control": "public, max-age=86400"})
                return

        # TSD Sync endpoints
        if path == "/api/v1/sync/bootstrap":
            device, _ = self._require_auth()
            wh = qs.get("warehouseId", [device["warehouse_id"]])[0]
            self._send_json(200, self.server.store.get_bootstrap(wh))
            return

        if path == "/api/v1/sync/delta":
            device, op = self._require_auth()
            wh = qs.get("warehouseId", [device["warehouse_id"]])[0]
            since = int(qs.get("sinceCursor", ["0"])[0])
            self.server.store.touch_operator_presence(op["operatorId"])
            self._send_json(200, self.server.store.get_delta(wh, since))
            return

        if path == "/api/v1/lookup":
            self._require_auth()
            code = qs.get("code", [""])[0]
            self._send_json(200, self.server.store.lookup_code(code))
            return

        if path == "/api/v1/docs":
            device, _ = self._require_auth()
            wh = qs.get("warehouseId", [device["warehouse_id"]])[0]
            self._send_json(200, {"documents": self.server.store.list_documents(wh, mask_blind=True)})
            return

        if path.startswith("/api/v1/docs/"):
            parts = path.split("/")
            if len(parts) == 5:
                self._require_auth()
                doc_id = unquote(parts[4])
                self._send_json(200, self.server.store.get_document_detail(doc_id, mask_blind=True))
                return

        # Admin API endpoints
        if path.startswith("/api/v1/admin/"):
            self._require_admin()

        if path == "/api/v1/admin/overview":
            wh_filter = qs.get("warehouseId", [None])[0]
            self._send_json(
                200,
                {
                    "warehouseId": wh_filter or self.server.config.default_warehouse_id,
                    "defaultDeviceToken": self.server.config.default_device_token,
                    "onecConfigured": self.server.onec_sync.enabled,
                    "onecUrl": self.server.config.onec_url,
                    "warehouses": self.server.store.list_warehouses(),
                    "operators": self.server.store.list_operators(),
                    "devices": self.server.store.list_devices(),
                    "products": self.server.store.list_products(),
                    "documents": self.server.store.list_documents(wh_filter),
                    "recentEvents": self.server.store.list_scan_events(limit=60),
                    "onecCommits": self.server.store.list_onec_commits(limit=20),
                    "deviceLogs": self.server.store.list_device_logs(limit=15),
                    "printJobs": self.server.store.list_print_jobs(limit=20),
                },
            )
            return

        if path == "/api/v1/admin/warehouses":
            self._send_json(200, {"warehouses": self.server.store.list_warehouses()})
            return

        if path == "/api/v1/admin/print-jobs":
            self._send_json(200, {"printJobs": self.server.store.list_print_jobs(limit=50)})
            return

        if path == "/api/v1/admin/diagnostics/logs":
            self._send_json(200, {"logs": self.server.store.list_device_logs(limit=30)})
            return

        if path == "/api/v1/admin/operators":
            self._send_json(200, {"operators": self.server.store.list_operators()})
            return

        if path == "/api/v1/admin/devices":
            self._send_json(200, {"devices": self.server.store.list_devices()})
            return

        if path == "/api/v1/admin/products":
            self._send_json(200, {"products": self.server.store.list_products()})
            return

        if path == "/api/v1/admin/documents":
            wh_filter = qs.get("warehouseId", [None])[0]
            self._send_json(200, {"documents": self.server.store.list_documents(wh_filter)})
            return

        if path == "/api/v1/admin/events":
            doc_id = qs.get("docId", [None])[0]
            self._send_json(200, {"events": self.server.store.list_scan_events(doc_id=doc_id, limit=150)})
            return

        if path == "/api/v1/admin/onec-commits":
            self._send_json(200, {"commits": self.server.store.list_onec_commits(limit=30)})
            return

        if path == "/api/v1/admin/free-ops":
            wh_filter = qs.get("warehouseId", [None])[0]
            self._send_json(200, {"drafts": self.server.store.list_free_operations(wh_filter)})
            return

        self._send_json(404, {"code": "NOT_FOUND", "message": f"Маршрут не найден: {path}"})

    def _route_post(self) -> None:
        parsed = urlparse(self.path)
        path = parsed.path.rstrip("/") or "/"

        # --- TSD Auth ---
        if path == "/api/v1/auth/badge-login":
            device = self._require_device()
            body = self._read_json()
            badge_code = str(body.get("badgeCode", ""))
            pin = str(body.get("pin", ""))
            op = self.server.store.authenticate_operator(badge_code, pin)
            access_tok, exp = create_jwt(
                {"sub": op["operatorId"], "role": op["role"], "deviceId": device["device_id"], "type": "access"},
                self.server.config.jwt_secret,
                self.server.config.access_token_ttl_sec,
            )
            refresh_tok, _ = create_jwt(
                {"sub": op["operatorId"], "deviceId": device["device_id"], "type": "refresh"},
                self.server.config.jwt_secret,
                self.server.config.refresh_token_ttl_sec,
            )
            expires_iso = datetime.fromtimestamp(exp, tz=timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
            self._send_json(
                200,
                {
                    "accessToken": access_tok,
                    "refreshToken": refresh_tok,
                    "expiresAt": expires_iso,
                    "operator": op,
                },
            )
            return

        if path == "/api/v1/auth/refresh":
            device = self._require_device()
            body = self._read_json()
            claims = verify_jwt(str(body.get("refreshToken", "")), self.server.config.jwt_secret)
            if not claims or claims.get("type") != "refresh":
                raise DomainError(401, "INVALID_REFRESH", "Refresh-токен недействителен")
            op = self.server.store.get_operator_by_id(str(claims["sub"]))
            if not op:
                raise DomainError(401, "OPERATOR_INACTIVE", "Оператор заблокирован")
            access_tok, exp = create_jwt(
                {"sub": op["operatorId"], "role": op["role"], "deviceId": device["device_id"], "type": "access"},
                self.server.config.jwt_secret,
                self.server.config.access_token_ttl_sec,
            )
            refresh_tok, _ = create_jwt(
                {"sub": op["operatorId"], "deviceId": device["device_id"], "type": "refresh"},
                self.server.config.jwt_secret,
                self.server.config.refresh_token_ttl_sec,
            )
            expires_iso = datetime.fromtimestamp(exp, tz=timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
            self._send_json(
                200,
                {
                    "accessToken": access_tok,
                    "refreshToken": refresh_tok,
                    "expiresAt": expires_iso,
                    "operator": op,
                },
            )
            return

        # --- TSD Sync & Document actions ---
        if path == "/api/v1/sync/events":
            device, op = self._require_auth()
            body = self._read_json()
            events = body.get("events")
            if not isinstance(events, list) or not events:
                raise DomainError(400, "EMPTY_EVENTS", "Передайте непустой массив events")
            res = self.server.store.push_scan_events(events, op["operatorId"], device["device_id"])
            for doc in res["updatedDocuments"]:
                self.server.broker.publish("document_updated", {"docId": doc["docId"], "version": doc["version"]})
            self._send_json(200, res)
            return

        if path.startswith("/api/v1/docs/") and path.endswith("/join"):
            parts = path.split("/")
            if len(parts) == 6:
                _, op = self._require_auth()
                doc_id = unquote(parts[4])
                doc = self.server.store.join_document(doc_id, op["operatorId"])
                self.server.broker.publish("document_updated", {"docId": doc["docId"], "version": doc["version"]})
                self._send_json(200, doc)
                return

        if path.startswith("/api/v1/docs/") and path.endswith("/complete"):
            parts = path.split("/")
            if len(parts) == 6:
                _, op = self._require_auth()
                doc_id = unquote(parts[4])
                body = self._read_json()
                accept_disc = bool(body.get("acceptDiscrepancies", False))
                force_stale = bool(body.get("forceWithStaleParticipants", False))
                if (accept_disc or force_stale) and str(op.get("role", "")).upper() == "PICKER":
                    raise DomainError(
                        403,
                        "FORBIDDEN_ROLE",
                        "Роль PICKER не имеет права принудительно закрывать документ с расхождениями (обратитесь к старшему смены)",
                    )
                res = self.server.store.complete_document(
                    doc_id=doc_id,
                    operator_id=op["operatorId"],
                    accept_discrepancies=accept_disc,
                    force_with_stale_participants=force_stale,
                    stale_threshold_sec=int(body.get("staleThresholdSec", 120)),
                    comment=str(body.get("comment", "")),
                    has_onec_remote=self.server.onec_sync.enabled,
                )
                if self.server.onec_sync.enabled:
                    delivery = self.server.onec_sync.deliver_pending_commits()
                    res["onecDelivery"] = delivery
                    res["document"] = self.server.store.get_document_detail(doc_id)
                self.server.broker.publish("document_completed", {"docId": doc_id, "status": "COMPLETED"})
                self._send_json(200, res)
                return

        if path == "/api/v1/diagnostics/logs":
            device = self._require_device()
            body = self._read_json()
            saved = self.server.store.save_device_log(
                device_id=device["device_id"],
                operator_id=body.get("operatorId"),
                app_version=body.get("appVersion"),
                log_text=str(body.get("logText", "")),
            )
            self._send_json(201, saved)
            return

        if path.startswith("/api/v1/admin/"):
            self._require_admin()

        if path == "/api/v1/admin/warehouses":
            body = self._read_json()
            wh = self.server.store.upsert_warehouse(
                warehouse_id=str(body.get("warehouseId", "")),
                name=str(body.get("name", "")),
                code=body.get("code"),
                active=bool(body.get("active", True)),
            )
            self._send_json(201, wh)
            return

        if path == "/api/v1/admin/onec/sync-now":
            res = self.server.onec_sync.sync_cycle()
            self._send_json(200, res)
            return

        # --- Admin API ---
        if path == "/api/v1/admin/operators":
            body = self._read_json()
            op = self.server.store.create_operator(
                display_name=str(body.get("displayName", "")),
                role=str(body.get("role", "RECEIVER")),
                badge_code=str(body.get("badgeCode", "")),
                pin=str(body.get("pin", "")),
                external_1c_id=body.get("external1cId"),
            )
            self.server.broker.publish("catalog_updated", {"entity": "operator"})
            self._send_json(201, op)
            return

        if path == "/api/v1/admin/devices":
            body = self._read_json()
            dev = self.server.store.register_device(
                serial_number=str(body.get("serialNumber", "")),
                model=str(body.get("model", "Android TSD")),
                warehouse_id=body.get("warehouseId"),
                device_id=body.get("deviceId"),
                device_token=body.get("deviceToken"),
            )
            self._send_json(201, dev)
            return

        if path == "/api/v1/admin/products":
            body = self._read_json()
            prod = self.server.store.upsert_product(
                sku_id=str(body.get("skuId", "")),
                article=str(body.get("article", "")),
                name=str(body.get("name", "")),
                base_unit=str(body.get("baseUnit", "шт")),
                track_expiry=bool(body.get("trackExpiry", False)),
                track_marking=bool(body.get("trackMarking", False)),
                series_policy=str(body.get("seriesPolicy", "NONE")),
                characteristics=body.get("characteristics") or [],
                packages=body.get("packages") or [],
                barcodes=body.get("barcodes") or [],
            )
            self.server.broker.publish("catalog_updated", {"entity": "product", "skuId": prod["skuId"]})
            self._send_json(201, prod)
            return

        if path.startswith("/api/v1/admin/products/") and path.endswith("/characteristics"):
            parts = path.split("/")
            if len(parts) == 7:
                sku_id = unquote(parts[5])
                body = self._read_json()
                prod = self.server.store.add_characteristic(
                    sku_id=sku_id,
                    name=str(body.get("name", "")),
                    code=body.get("code"),
                    characteristic_id=body.get("characteristicId"),
                )
                self.server.broker.publish("catalog_updated", {"entity": "characteristic", "skuId": sku_id})
                self._send_json(201, prod)
                return

        if path.startswith("/api/v1/admin/products/") and path.endswith("/packages"):
            parts = path.split("/")
            if len(parts) == 7:
                sku_id = unquote(parts[5])
                body = self._read_json()
                prod = self.server.store.add_package(
                    sku_id=sku_id,
                    name=str(body.get("name", "")),
                    multiplier=float(body.get("multiplier", 1.0)),
                    is_default=bool(body.get("isDefault", False)),
                    package_id=body.get("packageId"),
                )
                self.server.broker.publish("catalog_updated", {"entity": "package", "skuId": sku_id})
                self._send_json(201, prod)
                return

        if path.startswith("/api/v1/admin/products/") and path.endswith("/image"):
            parts = path.split("/")
            if len(parts) == 7:
                sku_id = unquote(parts[5])
                content_type = self.headers.get("Content-Type", "")
                if "application/json" in content_type:
                    body = self._read_json()
                    b64 = str(body.get("imageBase64", ""))
                    if "," in b64:
                        b64 = b64.split(",", 1)[1]
                    raw_img = base64.b64decode(b64)
                else:
                    raw_img = self._read_body()
                if not raw_img:
                    raise DomainError(400, "EMPTY_IMAGE", "Передайте изображение товара")
                img_hash = self.server.media.save_product_image(sku_id, raw_img)
                prod = self.server.store.update_product_image_hash(sku_id, img_hash)
                self.server.broker.publish("catalog_updated", {"entity": "image", "skuId": sku_id})
                self._send_json(200, prod)
                return

        if path.startswith("/api/v1/docs/") and path.endswith("/request-recount"):
            # POST /api/v1/docs/{docId}/request-recount
            parts = path.split("/")
            if len(parts) == 6:
                doc_id = unquote(parts[4])
                doc = self.server.store.request_recount(doc_id)
                self.server.broker.publish("document_updated", {"docId": doc_id, "version": doc["version"]})
                self._send_json(200, doc)
                return

        if path.startswith("/api/v1/docs/") and path.endswith("/recount"):
            # POST /api/v1/docs/{docId}/lines/{lineId}/recount
            parts = path.split("/")
            if len(parts) == 8 and parts[5] == "lines":
                _, op = self._require_auth()
                doc_id = unquote(parts[4])
                line_id = unquote(parts[6])
                body = self._read_json()
                if "countedQty" not in body:
                    raise DomainError(400, "MISSING_COUNTED_QTY", "Укажите фактическое количество пересчёта (countedQty)")
                doc = self.server.store.submit_line_recount(
                    doc_id=doc_id,
                    line_id=line_id,
                    operator_id=op["operatorId"],
                    counted_qty=float(body["countedQty"]),
                    allow_same_operator=bool(body.get("allowSameOperator", False)),
                )
                self.server.broker.publish("document_updated", {"docId": doc_id, "version": doc["version"]})
                self._send_json(200, doc)
                return

        if path == "/api/v1/print/label":
            operator_id = "ADMIN"
            if self.headers.get("Authorization", "").startswith("Bearer "):
                _, op = self._require_auth()
                operator_id = op["operatorId"]
            body = self._read_json()
            label_type = str(body.get("labelType") or "PRODUCT").strip().upper()
            copies = max(1, min(50, int(body.get("copies", 1))))

            if label_type == "PRODUCT":
                name = str(body.get("name") or "").strip()
                article = str(body.get("article") or "").strip()
                barcode = str(body.get("barcode") or "").strip()
                characteristic = body.get("characteristic")
                sku_id = str(body.get("skuId") or "").strip()
                if sku_id:
                    prod = self.server.store.get_product(sku_id)
                    if not name:
                        name = prod["name"]
                    if not article:
                        article = prod["article"]
                    if not barcode:
                        bcs = prod.get("barcodes") or []
                        barcode = bcs[0]["barcode"] if bcs else prod["article"]
                if not name and not barcode:
                    raise DomainError(400, "INVALID_LABEL", "Укажите skuId или name/barcode для этикетки товара")
                zpl_text = build_product_label_zpl(
                    name=name or article or barcode,
                    article=article or sku_id or "-",
                    barcode=barcode or article or sku_id,
                    characteristic=characteristic,
                    batch_number=body.get("batchNumber"),
                    expiry_date=body.get("expiryDate"),
                    copies=copies,
                )
            elif label_type == "PALLET":
                container_id = str(body.get("containerId") or "PAL-001").strip()
                doc_number = str(body.get("docNumber") or "-").strip()
                zpl_text = build_pallet_label_zpl(
                    container_id=container_id,
                    doc_number=doc_number,
                    counterparty=str(body.get("counterparty") or ""),
                    items_summary=str(body.get("itemsSummary") or ""),
                    copies=copies,
                )
            elif label_type == "SHIPPING_BOX":
                doc_number = str(body.get("docNumber") or "-").strip()
                zpl_text = build_shipping_box_label_zpl(
                    doc_number=doc_number,
                    counterparty=str(body.get("counterparty") or ""),
                    box_index=int(body.get("boxIndex", 1)),
                    total_boxes=int(body.get("totalBoxes", 1)),
                    copies=copies,
                )
            else:
                raise DomainError(400, "INVALID_LABEL_TYPE", f"Неподдерживаемый тип этикетки: {label_type}")

            printer_host = str(body.get("printerHost") or "").strip()
            printer_port = int(body.get("printerPort", 9100))
            tcp_res = None
            if printer_host:
                try:
                    tcp_res = send_zpl_tcp(zpl_text, printer_host, printer_port)
                except OSError as exc:
                    raise DomainError(502, "PRINTER_UNREACHABLE", f"Не удалось отправить ZPL на {printer_host}:{printer_port}: {exc}") from exc
                status = "SENT_TCP"
                target = f"{printer_host}:{printer_port}"
            else:
                status = "CLIENT_ZPL"
                target = "MOBILE_BT_OR_PREVIEW"

            job = self.server.store.record_print_job(
                operator_id=operator_id,
                label_type=label_type,
                target=target,
                copies=copies,
                status=status,
                zpl_text=zpl_text,
            )
            self._send_json(
                200,
                {
                    "jobId": job["jobId"],
                    "mode": status,
                    "labelType": label_type,
                    "copies": copies,
                    "zpl": zpl_text,
                    "tcpResult": tcp_res,
                },
            )
            return

        if path.startswith("/api/v1/docs/") and path.endswith("/report-shortage"):
            # POST /api/v1/docs/{docId}/lines/{lineId}/report-shortage
            parts = path.split("/")
            if len(parts) == 8 and parts[5] == "lines":
                _, op = self._require_auth()
                doc_id = unquote(parts[4])
                line_id = unquote(parts[6])
                body = self._read_json()
                doc = self.server.store.report_line_shortage(
                    doc_id=doc_id,
                    line_id=line_id,
                    operator_id=op["operatorId"],
                    comment=str(body.get("comment", "Пустая ячейка")),
                )
                self.server.broker.publish("document_updated", {"docId": doc_id, "shortageLineId": line_id})
                self._send_json(200, doc)
                return

        if path == "/api/v1/ops/transfer":
            _, op = self._require_auth()
            body = self._read_json()
            res = self.server.store.transfer_stock(
                operator_id=op["operatorId"],
                raw_barcode=str(body.get("rawBarcode", "")),
                from_cell=str(body.get("fromCell", "")),
                to_cell=str(body.get("toCell", "")),
                qty=float(body.get("qty", 1.0)),
                batch_number=str(body.get("batchNumber", "")),
                expiry_date=str(body.get("expiryDate", "")),
            )
            self._send_json(200, res)
            return

        if path == "/api/v1/free-ops/sync":
            device, op = self._require_auth()
            body = self._read_json()
            ops_list = body.get("operations") if isinstance(body.get("operations"), list) else []
            wh = str(body.get("warehouseId") or device["warehouse_id"])
            res = self.server.store.sync_free_operations(
                operator_id=op["operatorId"],
                device_id=device["device_id"],
                warehouse_id=wh,
                operations=ops_list,
            )
            if res["createdCount"] > 0:
                self.server.broker.publish("free_ops_updated", {"createdCount": res["createdCount"]})
            self._send_json(200, res)
            return

        if path.startswith("/api/v1/admin/free-ops/") and (path.endswith("/approve") or path.endswith("/reject")):
            parts = path.split("/")
            if len(parts) == 7:
                draft_id = unquote(parts[5])
                approve = parts[6] == "approve"
                body = self._read_json()
                draft = self.server.store.review_free_operation(
                    draft_id=draft_id,
                    approve=approve,
                    comment=str(body.get("comment", "")),
                    has_onec_remote=self.server.onec_sync.enabled,
                )
                self.server.broker.publish("free_ops_updated", {"draftId": draft_id, "status": draft["status"]})
                self._send_json(200, draft)
                return

        if path == "/api/v1/admin/receiving/import" or path == "/api/v1/admin/documents/import":
            body = self._read_json()
            doc = self.server.store.import_receiving_document(body)
            self.server.broker.publish("document_updated", {"docId": doc["docId"], "version": doc["version"]})
            self._send_json(201, doc)
            return

        if path == "/api/v1/admin/receiving/import-csv":
            body = self._read_json()
            parsed_doc = parse_receiving_csv(
                csv_text=str(body.get("csvText", "")),
                doc_number=str(body.get("docNumber", "")),
                counterparty_name=str(body.get("counterpartyName", "Импорт CSV")),
                warehouse_id=str(body.get("warehouseId", self.server.config.default_warehouse_id)),
                allow_unexpected_sku=bool(body.get("allowUnexpectedSku", True)),
                allow_over_receipt=bool(body.get("allowOverReceipt", False)),
            )
            doc = self.server.store.import_receiving_document(parsed_doc)
            self.server.broker.publish("document_updated", {"docId": doc["docId"], "version": doc["version"]})
            self._send_json(201, doc)
            return

        if path == "/api/v1/admin/app/upload":
            qs = parse_qs(parsed.query)
            ctype = (self.headers.get("Content-Type") or "").lower()
            try:
                if "application/json" in ctype:
                    body = self._read_json()
                    apk_b64 = str(body.get("apkBase64", ""))
                    apk_bytes = base64.b64decode(apk_b64) if apk_b64 else b""
                    v_code = int(body.get("versionCode", 0))
                    v_name = str(body.get("versionName", ""))
                    notes = str(body.get("releaseNotes", ""))
                    force_upd = bool(body.get("forceUpdate", False))
                else:
                    apk_bytes = self._read_body()
                    v_code = int(qs.get("versionCode", ["0"])[0] or "0")
                    v_name = qs.get("versionName", [""])[0]
                    notes = qs.get("releaseNotes", [""])[0]
                    force_upd = qs.get("forceUpdate", ["false"])[0].lower() in ("1", "true", "yes")
                meta = self.server.ota.publish_apk(
                    apk_bytes=apk_bytes,
                    version_code=v_code,
                    version_name=v_name,
                    release_notes=notes,
                    force_update=force_upd,
                )
            except ValueError as exc:
                raise DomainError(400, "INVALID_APK", str(exc)) from exc
            self.server.broker.publish("app_update_available", meta)
            self._send_json(201, meta)
            return

        self._send_json(404, {"code": "NOT_FOUND", "message": f"Маршрут не найден: {path}"})

    def _route_patch(self) -> None:
        parsed = urlparse(self.path)
        path = parsed.path.rstrip("/") or "/"
        if path.startswith("/api/v1/admin/"):
            self._require_admin()
        if path.startswith("/api/v1/admin/operators/"):
            parts = path.split("/")
            if len(parts) == 6:
                op_id = unquote(parts[5])
                body = self._read_json()
                op = self.server.store.update_operator(op_id, body)
                self.server.broker.publish("catalog_updated", {"entity": "operator"})
                self._send_json(200, op)
                return
        self._send_json(404, {"code": "NOT_FOUND", "message": f"Маршрут не найден: {path}"})

    def _handle_sse_stream(self) -> None:
        self.send_response(HTTPStatus.OK)
        self.send_header("Content-Type", "text/event-stream; charset=utf-8")
        self.send_header("Cache-Control", "no-cache")
        self.send_header("Connection", "keep-alive")
        self.send_header("Access-Control-Allow-Origin", "*")
        self.end_headers()

        q = self.server.broker.subscribe()
        try:
            self.wfile.write(b"event: connected\ndata: {\"status\":\"ok\"}\n\n")
            self.wfile.flush()
            while True:
                try:
                    msg = q.get(timeout=15.0)
                    self.wfile.write(msg.encode("utf-8"))
                    self.wfile.flush()
                except queue.Empty:
                    self.wfile.write(b": keepalive\n\n")
                    self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError, OSError):
            pass
        finally:
            self.server.broker.unsubscribe(q)
