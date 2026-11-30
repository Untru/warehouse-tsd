from __future__ import annotations

import base64
import json
import threading
import urllib.error
import urllib.request
from typing import Any

from .config import BffConfig
from .database import DomainError, WarehouseStore
from .media import MediaStore
from .sse import EventBroker


class OneCSyncWorker:
    """
    Двусторонний фоновый синхронизатор Warehouse BFF <-> HTTP-сервисы 1С (/hs/tsd/v1):
      1) Pull дельт из Плана обмена 1С (товары, характеристики, упаковки, ШК, ячейки, фото, приёмки) + ack;
      2) Retry-доставка завершённых комитов приёмки в 1С с идемпотентностью по commitId.
    """

    def __init__(self, config: BffConfig, store: WarehouseStore, media: MediaStore, broker: EventBroker) -> None:
        self.config = config
        self.store = store
        self.media = media
        self.broker = broker
        self._stop_event = threading.Event()
        self._thread: threading.Thread | None = None
        self._sync_lock = threading.Lock()

    @property
    def enabled(self) -> bool:
        return bool(self.config.onec_url)

    def start(self) -> None:
        if not self.enabled or self._thread is not None:
            return
        self._stop_event.clear()
        self._thread = threading.Thread(target=self._loop, name="onec-sync-worker", daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop_event.set()
        if self._thread is not None:
            self._thread.join(timeout=3.0)
            self._thread = None

    def _loop(self) -> None:
        while not self._stop_event.is_set():
            try:
                self.sync_cycle()
            except Exception as exc:
                print(f"[1C-SYNC] Ошибка цикла: {exc}", flush=True)
            self._stop_event.wait(timeout=max(5, self.config.onec_poll_sec))

    def _auth_headers(self) -> dict[str, str]:
        raw = f"{self.config.onec_user}:{self.config.onec_password}".encode("utf-8")
        return {"Authorization": "Basic " + base64.b64encode(raw).decode("ascii")}

    def _http_json(self, method: str, path: str, body: dict[str, Any] | None = None) -> dict[str, Any]:
        assert self.config.onec_url
        url = f"{self.config.onec_url}{path}"
        headers = self._auth_headers()
        data = None
        if body is not None:
            headers["Content-Type"] = "application/json; charset=utf-8"
            data = json.dumps(body, ensure_ascii=False).encode("utf-8")
        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        with urllib.request.urlopen(req, timeout=15) as resp:
            raw = resp.read()
            return json.loads(raw.decode("utf-8")) if raw else {}

    def _http_bytes(self, path: str) -> bytes:
        assert self.config.onec_url
        url = f"{self.config.onec_url}{path}"
        req = urllib.request.Request(url, headers=self._auth_headers(), method="GET")
        with urllib.request.urlopen(req, timeout=20) as resp:
            return resp.read()

    def sync_cycle(self) -> dict[str, Any]:
        if not self.enabled:
            return {"enabled": False, "pulled": 0, "delivered": 0, "failed": 0}
        with self._sync_lock:
            pull_res = self.pull_changes_once()
            push_res = self.deliver_pending_commits()
            return {"enabled": True, **pull_res, **push_res}

    def pull_changes_once(self) -> dict[str, Any]:
        if not self.enabled:
            return {"pulledProducts": 0, "pulledDocuments": 0, "pulledMedia": 0}

        wh = self.config.default_warehouse_id
        data = self._http_json("GET", f"/changes?warehouseId={wh}&limit=500")
        batch_id = data.get("batchId")

        pulled_warehouses = 0
        pulled_operators = 0
        pulled_products = 0
        pulled_docs = 0
        pulled_media = 0

        for w in data.get("warehouses") or []:
            self.store.upsert_warehouse(
                warehouse_id=w["warehouseId"],
                name=w.get("name") or w["warehouseId"],
                code=w.get("code") or w["warehouseId"],
                active=bool(w.get("active", True)),
            )
            pulled_warehouses += 1

        for c in data.get("cells") or []:
            self.store.upsert_cell(
                cell_id=c["cellId"],
                warehouse_id=c.get("warehouseId") or wh,
                code=c["code"],
                zone=c.get("zone") or "MAIN",
            )

        for op in data.get("operators") or []:
            ext_id = str(op.get("external1cId") or "").strip()
            if not ext_id:
                continue
            self.store.upsert_operator_from_1c(
                external_1c_id=ext_id,
                display_name=str(op.get("displayName") or ext_id),
                role=str(op.get("role") or "RECEIVER"),
                badge_code=op.get("badgeCode"),
                pin=str(op.get("pin") or "1234"),
                active=bool(op.get("active", True)),
            )
            pulled_operators += 1

        chars_by_sku: dict[str, list[dict[str, Any]]] = {}
        for ch in data.get("characteristics") or []:
            chars_by_sku.setdefault(ch["skuId"], []).append(ch)

        pkgs_by_sku: dict[str, list[dict[str, Any]]] = {}
        for pk in data.get("packages") or []:
            pkgs_by_sku.setdefault(pk["skuId"], []).append(pk)

        bcs_by_sku: dict[str, list[dict[str, Any]]] = {}
        for bc in data.get("barcodes") or []:
            bcs_by_sku.setdefault(bc["skuId"], []).append(bc)

        for p in data.get("products") or []:
            sku_id = p["skuId"]
            img_hash = None
            img_file_id = p.get("imageFileId")
            if img_file_id:
                try:
                    raw_img = self._http_bytes(f"/media/{img_file_id}")
                    if raw_img:
                        img_hash = self.media.save_product_image(sku_id, raw_img)
                        pulled_media += 1
                except Exception as exc:
                    print(f"[1C-SYNC] Не удалось скачать фото {img_file_id} для {sku_id}: {exc}", flush=True)

            self.store.upsert_product(
                sku_id=sku_id,
                article=p.get("article") or sku_id,
                name=p["name"],
                base_unit=p.get("baseUnit") or "шт",
                track_expiry=bool(p.get("trackExpiry", False)),
                track_marking=bool(p.get("trackMarking", False)),
                series_policy=p.get("seriesPolicy") or "NONE",
                image_hash=img_hash,
                characteristics=chars_by_sku.get(sku_id, []),
                packages=pkgs_by_sku.get(sku_id, []),
                barcodes=bcs_by_sku.get(sku_id, []),
            )
            pulled_products += 1

        for doc in data.get("documents") or []:
            try:
                self.store.import_receiving_document(doc)
                pulled_docs += 1
            except DomainError as err:
                if err.code == "DOC_COMPLETED":
                    # Документ уже завершён в BFF — пропускаем без срыва обмена
                    continue
                raise

        if batch_id and (pulled_warehouses or pulled_operators or pulled_products or pulled_docs or data.get("cells")):
            self._http_json("POST", f"/changes/{batch_id}/ack", {})
            self.broker.publish("catalog_updated", {"source": "1C", "batchId": batch_id})
            if pulled_docs:
                self.broker.publish("document_updated", {"source": "1C"})

        return {
            "batchId": batch_id,
            "pulledWarehouses": pulled_warehouses,
            "pulledOperators": pulled_operators,
            "pulledProducts": pulled_products,
            "pulledDocuments": pulled_docs,
            "pulledMedia": pulled_media,
        }

    def deliver_pending_commits(self) -> dict[str, Any]:
        if not self.enabled:
            return {"delivered": 0, "failed": 0}

        delivered = 0
        failed = 0
        for commit in self.store.get_pending_onec_commits(limit=20):
            commit_id = commit["commit_id"]
            doc_id = commit["doc_id"]
            payload = commit["payload"]
            is_free_op = payload.get("entityType") == "FREE_OP" or str(doc_id).startswith("FREE-")
            endpoint = f"/free-ops/{doc_id}/commit" if is_free_op else f"/documents/{doc_id}/commit"
            try:
                resp = self._http_json("POST", endpoint, payload)
                self.store.mark_onec_commit_result(
                    commit_id=commit_id,
                    delivered=True,
                    external_ref=resp.get("external1cDocRef"),
                )
                delivered += 1
            except (urllib.error.URLError, urllib.error.HTTPError, TimeoutError, OSError) as exc:
                self.store.mark_onec_commit_result(commit_id=commit_id, delivered=False, error=str(exc))
                failed += 1
        return {"delivered": delivered, "failed": failed}
