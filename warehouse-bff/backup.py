from __future__ import annotations

import argparse
import gzip
import shutil
import sqlite3
from datetime import datetime, timezone
from pathlib import Path
from typing import Any


def run_hot_backup(
    db_path: Path,
    backup_dir: Path,
    keep: int = 14,
    compress: bool = True,
) -> dict[str, Any]:
    """
    Выполняет горячее резервное копирование SQLite (безопасно при активном WAL),
    проверяет целостность (PRAGMA integrity_check), сжимает в .gz и удаляет старые копии.
    """
    if not db_path.exists():
        raise FileNotFoundError(f"Файл БД не найден: {db_path}")

    backup_dir.mkdir(parents=True, exist_ok=True)
    ts = datetime.now(timezone.utc).strftime("%Y%m%d-%H%M%S")
    raw_dest = backup_dir / f"warehouse-{ts}.sqlite"

    src_conn = sqlite3.connect(str(db_path), timeout=30.0)
    dst_conn = sqlite3.connect(str(raw_dest))
    try:
        src_conn.backup(dst_conn)
        integrity_row = dst_conn.execute("PRAGMA integrity_check").fetchone()
        integrity_ok = bool(integrity_row and str(integrity_row[0]).lower() == "ok")
    finally:
        dst_conn.close()
        src_conn.close()

    if not integrity_ok:
        raw_dest.unlink(missing_ok=True)
        raise RuntimeError("Проверка целостности копии SQLite (PRAGMA integrity_check) не пройдена")

    if compress:
        gz_dest = Path(str(raw_dest) + ".gz")
        with raw_dest.open("rb") as f_in, gzip.open(gz_dest, "wb", compresslevel=6) as f_out:
            shutil.copyfileobj(f_in, f_out)
        raw_dest.unlink(missing_ok=True)
        final_path = gz_dest
    else:
        final_path = raw_dest

    # Ротация: оставляем только последние `keep` архивов
    pattern = "warehouse-*.sqlite.gz" if compress else "warehouse-*.sqlite"
    existing = sorted(backup_dir.glob(pattern), key=lambda p: p.stat().st_mtime, reverse=True)
    removed: list[str] = []
    for old in existing[max(1, keep) :]:
        old.unlink(missing_ok=True)
        removed.append(old.name)

    return {
        "backupFile": str(final_path),
        "sizeBytes": final_path.stat().st_size,
        "integrityOk": integrity_ok,
        "removedOld": removed,
    }


def main() -> None:
    parser = argparse.ArgumentParser(description="Горячий бэкап SQLite БД Warehouse BFF")
    parser.add_argument(
        "--db",
        type=Path,
        default=Path(__file__).resolve().parent / "data" / "warehouse.db",
        help="Путь к рабочей SQLite БД",
    )
    parser.add_argument(
        "--out",
        type=Path,
        default=Path(__file__).resolve().parent / "data" / "backups",
        help="Каталог для сохранения резервных копий",
    )
    parser.add_argument("--keep", type=int, default=14, help="Сколько последних копий хранить")
    parser.add_argument("--no-compress", action="store_true", help="Не сжимать копию в gzip")
    args = parser.parse_args()

    result = run_hot_backup(args.db, args.out, keep=args.keep, compress=not args.no_compress)
    print(f"[BACKUP OK] {result['backupFile']} ({result['sizeBytes']} bytes, integrity={result['integrityOk']})")


if __name__ == "__main__":
    main()
