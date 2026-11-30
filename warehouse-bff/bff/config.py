from __future__ import annotations

import os
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True)
class BffConfig:
    host: str = "127.0.0.1"
    port: int = 8080
    db_path: Path = Path(__file__).resolve().parent.parent / "data" / "warehouse.db"
    media_dir: Path = Path(__file__).resolve().parent.parent / "data" / "media"
    releases_dir: Path = Path(__file__).resolve().parent.parent / "data" / "releases"
    static_dir: Path = Path(__file__).resolve().parent.parent / "static"
    jwt_secret: str = "warehouse-tsd-dev-secret-change-in-prod"
    access_token_ttl_sec: int = 12 * 3600
    refresh_token_ttl_sec: int = 7 * 24 * 3600
    default_device_token: str = "DEV-TSD-TOKEN-001"
    default_warehouse_id: str = "MAIN-WH-01"
    onec_url: str | None = None
    onec_user: str = "tsd_service"
    onec_password: str = ""
    onec_poll_sec: int = 30
    admin_api_key: str | None = None
    log_format: str = "text"

    @classmethod
    def from_env(
        cls,
        host: str | None = None,
        port: int | None = None,
        db_path: str | Path | None = None,
        media_dir: str | Path | None = None,
        onec_url: str | None = None,
        admin_api_key: str | None = None,
    ) -> "BffConfig":
        base = cls()
        eff_onec = onec_url if onec_url is not None else (os.environ.get("BFF_ONEC_URL") or None)
        eff_admin_key = admin_api_key if admin_api_key is not None else (os.environ.get("BFF_ADMIN_API_KEY") or None)
        return cls(
            host=host or os.environ.get("BFF_HOST", base.host),
            port=int(port or os.environ.get("BFF_PORT", base.port)),
            db_path=Path(db_path or os.environ.get("BFF_DB_PATH", str(base.db_path))),
            media_dir=Path(media_dir or os.environ.get("BFF_MEDIA_DIR", str(base.media_dir))),
            releases_dir=Path(os.environ.get("BFF_RELEASES_DIR", str(base.releases_dir))),
            static_dir=base.static_dir,
            jwt_secret=os.environ.get("BFF_JWT_SECRET", base.jwt_secret),
            default_device_token=os.environ.get("BFF_DEVICE_TOKEN", base.default_device_token),
            default_warehouse_id=os.environ.get("BFF_WAREHOUSE_ID", base.default_warehouse_id),
            onec_url=eff_onec.rstrip("/") if eff_onec else None,
            onec_user=os.environ.get("BFF_ONEC_USER", base.onec_user),
            onec_password=os.environ.get("BFF_ONEC_PASSWORD", base.onec_password),
            onec_poll_sec=int(os.environ.get("BFF_ONEC_POLL_SEC", base.onec_poll_sec)),
            admin_api_key=eff_admin_key.strip() if eff_admin_key else None,
            log_format=os.environ.get("BFF_LOG_FORMAT", base.log_format).strip().lower() or "text",
        )
