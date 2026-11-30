from __future__ import annotations

import argparse
import signal
import threading
from pathlib import Path

from bff.config import BffConfig
from bff.server import WarehouseBffServer


def main() -> None:
    parser = argparse.ArgumentParser(description="Warehouse BFF Server (Android TSD + 1C + Web Admin)")
    parser.add_argument("--host", default=None, help="Bind host (default: 127.0.0.1)")
    parser.add_argument("--port", type=int, default=None, help="Bind port (default: 8080)")
    parser.add_argument("--db", default=None, help="Path to SQLite database file")
    parser.add_argument("--media", default=None, help="Path to WebP media cache directory")
    parser.add_argument("--no-seed", action="store_true", help="Do not seed demo data on empty DB")
    parser.add_argument("--fresh", action="store_true", help="Reset DB and media directory before startup (for tests)")
    args = parser.parse_args()

    config = BffConfig.from_env(
        host=args.host,
        port=args.port,
        db_path=Path(args.db) if args.db else None,
        media_dir=Path(args.media) if args.media else None,
    )
    if args.fresh:
        import shutil
        for p in (config.db_path, Path(f"{config.db_path}-wal"), Path(f"{config.db_path}-shm")):
            p.unlink(missing_ok=True)
        shutil.rmtree(config.media_dir, ignore_errors=True)
    server = WarehouseBffServer(config, seed_demo=not args.no_seed)

    def _handle_stop(_signum: int, _frame: object) -> None:
        threading.Thread(target=server.shutdown, daemon=True).start()

    for sig_name in ("SIGINT", "SIGTERM", "SIGBREAK"):
        sig = getattr(signal, sig_name, None)
        if sig is not None:
            signal.signal(sig, _handle_stop)

    print("============================================================", flush=True)
    print(f" Warehouse BFF запущен: http://{config.host}:{config.port}")
    print(f" Админка (пользователи, загрузка приёмки): http://{config.host}:{config.port}/admin")
    print(f" Веб-ТСД (приёмка, оффлайн, HID/ручной):   http://{config.host}:{config.port}/tsd")
    print(f" Device Token по умолчанию:                {config.default_device_token}")
    print("============================================================")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nОстановка Warehouse BFF...")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
