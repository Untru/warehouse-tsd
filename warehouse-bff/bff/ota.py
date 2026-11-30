from __future__ import annotations

import hashlib
import json
from datetime import datetime, timezone
from pathlib import Path
from typing import Any


APK_FILENAME = "warehouse-tsd-latest.apk"
META_FILENAME = "metadata.json"


class OtaReleaseStore:
    """Хранилище OTA-обновлений Android APK для раздачи по локальной сети с BFF."""

    def __init__(self, releases_dir: Path) -> None:
        self.releases_dir = releases_dir
        self.releases_dir.mkdir(parents=True, exist_ok=True)

    @property
    def apk_path(self) -> Path:
        return self.releases_dir / APK_FILENAME

    @property
    def meta_path(self) -> Path:
        return self.releases_dir / META_FILENAME

    def get_latest_metadata(self) -> dict[str, Any]:
        apk = self.apk_path
        if not apk.exists() or apk.stat().st_size == 0:
            return {
                "available": False,
                "versionCode": 0,
                "versionName": "",
                "sha256": "",
                "sizeBytes": 0,
                "downloadUrl": "/api/v1/app/download",
                "releaseNotes": "",
                "updatedAt": "",
                "forceUpdate": False,
            }

        meta: dict[str, Any] = {}
        if self.meta_path.exists():
            try:
                loaded = json.loads(self.meta_path.read_text(encoding="utf-8"))
                if isinstance(loaded, dict):
                    meta = loaded
            except (OSError, json.JSONDecodeError):
                meta = {}

        size_bytes = apk.stat().st_size
        sha256 = str(meta.get("sha256") or "")
        if not sha256 or int(meta.get("sizeBytes") or 0) != size_bytes:
            sha256 = self._compute_sha256(apk)

        return {
            "available": True,
            "versionCode": int(meta.get("versionCode") or 1),
            "versionName": str(meta.get("versionName") or "0.0.0"),
            "sha256": sha256,
            "sizeBytes": size_bytes,
            "downloadUrl": "/api/v1/app/download",
            "releaseNotes": str(meta.get("releaseNotes") or ""),
            "updatedAt": str(meta.get("updatedAt") or datetime.fromtimestamp(apk.stat().st_mtime, tz=timezone.utc).isoformat()),
            "forceUpdate": bool(meta.get("forceUpdate", False)),
        }

    def publish_apk(
        self,
        apk_bytes: bytes,
        version_code: int,
        version_name: str,
        release_notes: str = "",
        force_update: bool = False,
    ) -> dict[str, Any]:
        if len(apk_bytes) < 4 or apk_bytes[:2] != b"PK":
            raise ValueError("Файл не является корректным APK (ZIP-архивом)")
        if version_code <= 0:
            raise ValueError("versionCode должен быть положительным целым числом")

        self.releases_dir.mkdir(parents=True, exist_ok=True)
        tmp_apk = self.releases_dir / f"{APK_FILENAME}.tmp"
        tmp_apk.write_bytes(apk_bytes)
        tmp_apk.replace(self.apk_path)

        sha256 = hashlib.sha256(apk_bytes).hexdigest()
        meta = {
            "versionCode": int(version_code),
            "versionName": version_name.strip() or f"0.0.{version_code}",
            "sha256": sha256,
            "sizeBytes": len(apk_bytes),
            "releaseNotes": release_notes.strip(),
            "forceUpdate": bool(force_update),
            "updatedAt": datetime.now(timezone.utc).isoformat(),
        }
        tmp_meta = self.releases_dir / f"{META_FILENAME}.tmp"
        tmp_meta.write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")
        tmp_meta.replace(self.meta_path)
        return self.get_latest_metadata()

    @staticmethod
    def _compute_sha256(path: Path) -> str:
        h = hashlib.sha256()
        with path.open("rb") as f:
            for chunk in iter(lambda: f.read(65536), b""):
                h.update(chunk)
        return h.hexdigest()
