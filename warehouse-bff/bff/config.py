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
    static_dir: Path = Path(__file__).resolve().parent.parent / "static"
    jwt_secret: str = "warehouse-tsd-dev-secret-change-in-prod"
    access_token_ttl_sec: int = 12 * 3600
    refresh_token_ttl_sec: int = 7 * 24 * 3600
    default_device_token: str = "DEV-TSD-TOKEN-001"
    default_warehouse_id: str = "MAIN-WH-01"

    @classmethod
    def from_env(
        cls,
        host: str | None = None,
        port: int | None = None,
        db_path: str | Path | None = None,
        media_dir: str | Path | None = None,
    ) -> "BffConfig":
        base = cls()
        return cls(
            host=host or os.environ.get("BFF_HOST", base.host),
            port=int(port or os.environ.get("BFF_PORT", base.port)),
            db_path=Path(db_path or os.environ.get("BFF_DB_PATH", str(base.db_path))),
            media_dir=Path(media_dir or os.environ.get("BFF_MEDIA_DIR", str(base.media_dir))),
            static_dir=base.static_dir,
            jwt_secret=os.environ.get("BFF_JWT_SECRET", base.jwt_secret),
            default_device_token=os.environ.get("BFF_DEVICE_TOKEN", base.default_device_token),
            default_warehouse_id=os.environ.get("BFF_WAREHOUSE_ID", base.default_warehouse_id),
        )
