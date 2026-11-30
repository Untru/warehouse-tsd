from __future__ import annotations

import threading
import time
from typing import Any


def _esc(val: str) -> str:
    return val.replace("\\", "\\\\").replace('"', '\\"').replace("\n", " ")


class MetricsRegistry:
    """Потокобезопасный экспортер метрик Warehouse BFF в формате Prometheus text 0.0.4."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._started_at = time.monotonic()
        self._http_requests: dict[tuple[str, str, int], int] = {}

    def record_http(self, method: str, path: str, status: int) -> None:
        # Нормализуем динамические сегменты ID, чтобы не раздувать кардинальность лейблов
        parts = [p for p in path.split("?", 1)[0].split("/") if p]
        norm_parts: list[str] = []
        for idx, seg in enumerate(parts):
            if idx >= 3 and parts[0] == "api" and parts[1] == "v1":
                if parts[2] in ("docs", "media") and idx in (3, 5):
                    norm_parts.append(":id")
                    continue
                if parts[2] == "admin" and len(parts) > 4 and parts[3] in ("operators", "products") and idx == 4:
                    norm_parts.append(":id")
                    continue
            norm_parts.append(seg)
        route = "/" + "/".join(norm_parts)
        key = (method.upper(), route, int(status))
        with self._lock:
            self._http_requests[key] = self._http_requests.get(key, 0) + 1

    def render_prometheus(self, db_stats: dict[str, Any], sse_subscribers: int) -> str:
        uptime = max(0.0, time.monotonic() - self._started_at)
        lines: list[str] = [
            "# HELP warehouse_uptime_seconds Время работы Warehouse BFF в секундах.",
            "# TYPE warehouse_uptime_seconds gauge",
            f"warehouse_uptime_seconds {uptime:.2f}",
            "# HELP warehouse_sse_subscribers Количество активных SSE-подписчиков (ТСД и админка).",
            "# TYPE warehouse_sse_subscribers gauge",
            f"warehouse_sse_subscribers {int(sse_subscribers)}",
            "# HELP warehouse_warehouses_total Количество настроенных складов.",
            "# TYPE warehouse_warehouses_total gauge",
            f"warehouse_warehouses_total {int(db_stats.get('warehouses', 0))}",
            "# HELP warehouse_operators_active Количество активных операторов.",
            "# TYPE warehouse_operators_active gauge",
            f"warehouse_operators_active {int(db_stats.get('activeOperators', 0))}",
            "# HELP warehouse_print_jobs_total Всего заданий печати ZPL.",
            "# TYPE warehouse_print_jobs_total counter",
            f"warehouse_print_jobs_total {int(db_stats.get('printJobs', 0))}",
            "# HELP warehouse_documents_by_status Количество складских документов по статусу.",
            "# TYPE warehouse_documents_by_status gauge",
        ]
        for st, cnt in sorted((db_stats.get("documentsByStatus") or {}).items()):
            lines.append(f'warehouse_documents_by_status{{status="{_esc(st)}"}} {int(cnt)}')

        lines.extend(
            [
                "# HELP warehouse_scan_events_total Количество событий сканирования по статусу обработки.",
                "# TYPE warehouse_scan_events_total counter",
            ]
        )
        for st, cnt in sorted((db_stats.get("scanEventsByState") or {}).items()):
            lines.append(f'warehouse_scan_events_total{{state="{_esc(st)}"}} {int(cnt)}')

        lines.extend(
            [
                "# HELP warehouse_onec_commits_total Количество комитов в 1С по статусу доставки.",
                "# TYPE warehouse_onec_commits_total counter",
            ]
        )
        for st, cnt in sorted((db_stats.get("onecCommitsByStatus") or {}).items()):
            lines.append(f'warehouse_onec_commits_total{{delivery_status="{_esc(st)}"}} {int(cnt)}')

        lines.extend(
            [
                "# HELP warehouse_http_requests_total Количество HTTP-запросов к BFF.",
                "# TYPE warehouse_http_requests_total counter",
            ]
        )
        with self._lock:
            snapshot = sorted(self._http_requests.items())
        for (method, route, status), cnt in snapshot:
            lines.append(
                f'warehouse_http_requests_total{{method="{_esc(method)}",route="{_esc(route)}",status="{status}"}} {cnt}'
            )

        return "\n".join(lines) + "\n"
