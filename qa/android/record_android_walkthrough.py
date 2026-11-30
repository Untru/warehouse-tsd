from __future__ import annotations

import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

SDK = Path(os.environ["LOCALAPPDATA"]) / "Android" / "Sdk"
ADB = str(SDK / "platform-tools" / "adb.exe")
REPO_ROOT = Path(__file__).resolve().parents[2]
VIDEOS_DIR = REPO_ROOT / "qa" / "videos"
SERIAL = os.environ.get("ANDROID_SERIAL", "emulator-5556")
BFF_PORT = 8080
BFF_BASE = f"http://127.0.0.1:{BFF_PORT}"


def adb(*args: str, check: bool = True) -> subprocess.CompletedProcess[bytes]:
    cmd = [ADB, "-s", SERIAL, *args]
    return subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=check)


def api_post(path: str, payload: dict) -> dict:
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(
        f"{BFF_BASE}{path}",
        data=data,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        return json.loads(resp.read().decode("utf-8"))


def api_get(path: str) -> dict:
    with urllib.request.urlopen(f"{BFF_BASE}{path}", timeout=10) as resp:
        return json.loads(resp.read().decode("utf-8"))


def dump_ui_xml() -> ET.Element:
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    raw = adb("exec-out", "cat", "/sdcard/ui.xml").stdout.decode("utf-8", errors="replace")
    return ET.fromstring(raw)


def find_node(text_substr: str, timeout_s: float = 12.0, exact: bool = False) -> tuple[int, int, str]:
    deadline = time.time() + timeout_s
    last_texts: list[str] = []
    while time.time() < deadline:
        try:
            root = dump_ui_xml()
            last_texts = []
            for node in root.iter("node"):
                txt = node.attrib.get("text", "") or node.attrib.get("content-desc", "")
                if txt:
                    last_texts.append(txt)
                matched = (txt.strip().lower() == text_substr.lower()) if exact else (text_substr.lower() in txt.lower())
                if matched:
                    bounds = node.attrib.get("bounds", "")
                    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", bounds)
                    if m:
                        x1, y1, x2, y2 = map(int, m.groups())
                        return (x1 + x2) // 2, (y1 + y2) // 2, txt
        except Exception:
            pass
        time.sleep(0.5)
    raise AssertionError(f"UI element {'==' if exact else 'containing'} '{text_substr}' not found within {timeout_s}s. Seen: {last_texts[:25]}")


def find_edit_text_centers() -> list[tuple[int, int]]:
    root = dump_ui_xml()
    centers: list[tuple[int, int]] = []
    for node in root.iter("node"):
        if node.attrib.get("class") == "android.widget.EditText":
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib.get("bounds", ""))
            if m:
                x1, y1, x2, y2 = map(int, m.groups())
                centers.append(((x1 + x2) // 2, (y1 + y2) // 2))
    return centers


def tap_text(text_substr: str, timeout_s: float = 12.0, exact: bool = False) -> None:
    x, y, matched = find_node(text_substr, timeout_s=timeout_s, exact=exact)
    print(f"  [TAP] '{matched}' @ ({x}, {y})", flush=True)
    adb("shell", "input", "tap", str(x), str(y))


def wait_for_text(text_substr: str, timeout_s: float = 12.0) -> str:
    _, _, matched = find_node(text_substr, timeout_s=timeout_s)
    print(f"  [OK] found '{matched}'", flush=True)
    return matched


def clear_and_type(text: str) -> None:
    # Выделить всё и заменить через backspace + input text
    adb("shell", "input", "keyevent", "KEYCODE_MOVE_END")
    for _ in range(16):
        adb("shell", "input", "keyevent", "KEYCODE_DEL")
    adb("shell", "input", "text", text)


def srt_time(ms: int) -> str:
    h = ms // 3_600_000
    m = (ms % 3_600_000) // 60_000
    s = (ms % 60_000) // 1000
    mmm = ms % 1000
    return f"{h:02d}:{m:02d}:{s:02d},{mmm:03d}"


def write_srt(cues: list[tuple[int, str]], path: Path, tail_ms: int = 2500) -> None:
    lines: list[str] = []
    for idx, (start_ms, text) in enumerate(cues, start=1):
        end_ms = cues[idx][0] if idx < len(cues) else start_ms + tail_ms
        lines.append(f"{idx}\n{srt_time(start_ms)} --> {srt_time(end_ms)}\n{text}\n")
    path.write_text("\n".join(lines), encoding="utf-8")


def main() -> None:
    VIDEOS_DIR.mkdir(parents=True, exist_ok=True)
    tmpdir = Path(tempfile.mkdtemp(prefix="warehouse-emu-"))
    bff_proc: subprocess.Popen[str] | None = None
    rec_proc: subprocess.Popen[bytes] | None = None

    try:
        # 1. Поднимаем чистый Warehouse BFF на 127.0.0.1:8080 (на эмуляторе доступен как 10.0.2.2:8080)
        print("[1/7] Starting fresh Warehouse BFF on 127.0.0.1:8080...", flush=True)
        bff_proc = subprocess.Popen(
            [
                sys.executable,
                str(REPO_ROOT / "warehouse-bff" / "run.py"),
                "--fresh",
                "--host",
                "127.0.0.1",
                "--port",
                str(BFF_PORT),
                "--db",
                str(tmpdir / "warehouse.db"),
                "--media",
                str(tmpdir / "media"),
            ],
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
        )
        for _ in range(40):
            try:
                if api_get("/health").get("status") == "ok":
                    break
            except Exception:
                time.sleep(0.2)
        else:
            raise RuntimeError("Warehouse BFF did not start on port 8080")

        # 2. Заводим нового пользователя и загружаем приёмку ПР-EMU-001
        print("[2/7] Creating operator EMP-77701 and importing receiving ПР-EMU-001...", flush=True)
        api_post(
            "/api/v1/admin/operators",
            {
                "displayName": "Смирнова Анна",
                "role": "SHIFT_LEAD",
                "badgeCode": "EMP-77701",
                "pin": "1234",
                "external1cId": "1C-SMIRNOVA",
            },
        )
        api_post(
            "/api/v1/admin/receiving/import",
            {
                "docNumber": "ПР-EMU-001",
                "counterpartyName": "ООО ЭмуляторПоставка",
                "allowUnexpectedSku": True,
                "allowOverReceipt": False,
                "lines": [
                    {"lineId": "1", "skuId": "SKU-001", "expectedCellId": "CELL-A01", "plannedQty": 10},
                    {"lineId": "2", "skuId": "SKU-002", "expectedCellId": "CELL-B03", "plannedQty": 2},
                    {"lineId": "3", "skuId": "SKU-003", "expectedCellId": "CELL-C02", "plannedQty": 6},
                ],
            },
        )

        # 3. Сброс состояния приложения и разблокировка экрана
        print("[3/7] Resetting app state and waking emulator...", flush=True)
        adb("shell", "pm", "clear", "com.warehouse.tsd")
        adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
        adb("shell", "input", "keyevent", "82")
        adb("shell", "rm", "-f", "/sdcard/tsd-emu-raw.mp4")

        # 4. Старт записи экрана на эмуляторе
        print("[4/7] Starting adb screenrecord...", flush=True)
        rec_proc = subprocess.Popen(
            [ADB, "-s", SERIAL, "shell", "screenrecord", "--size", "720x1600", "--bit-rate", "4000000", "/sdcard/tsd-emu-raw.mp4"],
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
        t0 = time.monotonic()
        cues: list[tuple[int, str]] = []

        def mark(caption: str) -> None:
            ms = max(0, int((time.monotonic() - t0) * 1000))
            cues.append((ms, caption))
            print(f"\n>>> [{ms/1000:5.1f}s] {caption}", flush=True)

        time.sleep(0.6)

        # Шаг 1: Запуск Android-приложения
        mark("1. Запускаем нативное Android-приложение «Склад ТСД»")
        adb("shell", "am", "start", "-n", "com.warehouse.tsd/.MainActivity")
        wait_for_text("Вход на смену")
        time.sleep(1.5)

        # Шаг 2: Скан бейджа нового пользователя через Broadcast Intent
        mark("2. Сканируем бейдж EMP-77701 (Смирнова Анна) через Broadcast Intent")
        adb(
            "shell",
            "am",
            "broadcast",
            "-a",
            "com.warehouse.tsd.SCAN",
            "--es",
            "com.symbol.datawedge.data_string",
            "EMP-77701",
        )
        wait_for_text("EMP-77701")
        time.sleep(1.5)

        # Шаг 3: Вход на смену и загрузка приёмок с BFF
        mark("3. Входим на смену — приёмка ПР-EMU-001 появляется на экране ТСД")
        tap_text("Начать смену")
        wait_for_text("Приёмка ПР-EMU-001", timeout_s=15.0)
        time.sleep(2.0)

        # Шаг 4: Открываем приёмку ПР-EMU-001
        mark("4. Открываем приёмку ПР-EMU-001 (товары и WebP-фото загружены)")
        tap_text("Приёмка ПР-EMU-001")
        wait_for_text("Болт М8х40")
        time.sleep(2.0)

        # Шаг 5: Broadcast-скан коробки болтов (x10)
        mark("5. Пикаем коробку болтов (×10) через Broadcast Intent")
        adb(
            "shell",
            "am",
            "broadcast",
            "-a",
            "com.warehouse.tsd.SCAN",
            "--es",
            "com.symbol.datawedge.data_string",
            "14607001234564",
            "--es",
            "com.symbol.datawedge.label_type",
            "EAN128",
        )
        wait_for_text("Факт: 10.0 / План: 10.0")
        time.sleep(2.2)

        # Шаг 6: GS1 DataMatrix «Честный ЗНАК» для 2 шуруповёртов
        mark("6. Пикаем 2 шуруповёрта через GS1 DataMatrix «Честный ЗНАК»")
        for sn in ("SN001", "SN002"):
            adb(
                "shell",
                "am",
                "broadcast",
                "-a",
                "com.warehouse.tsd.SCAN",
                "--es",
                "com.symbol.datawedge.data_string",
                f"]d2010460700987654321{sn}",
                "--es",
                "com.symbol.datawedge.label_type",
                "DATAMATRIX",
            )
            time.sleep(1.0)
        wait_for_text("Факт: 2.0 / План: 2.0")
        time.sleep(1.8)

        # Шаг 7: Ручной ввод с клавиатуры (6 рулонов ленты)
        mark("7. Вводим 6 рулонов ленты вручную с клавиатуры (ШК + количество)")
        edits = find_edit_text_centers()
        assert len(edits) >= 2, f"Expected 2 EditTexts on ReceivingScreen, found {edits}"
        adb("shell", "input", "tap", str(edits[0][0]), str(edits[0][1]))
        time.sleep(0.4)
        adb("shell", "input", "text", "4607005551112")
        time.sleep(0.5)
        adb("shell", "input", "tap", str(edits[1][0]), str(edits[1][1]))
        time.sleep(0.4)
        clear_and_type("6")
        time.sleep(0.5)
        adb("shell", "input", "keyevent", "KEYCODE_BACK")  # скрыть экранную клавиатуру, если мешает
        time.sleep(0.4)
        tap_text("+", exact=True)
        wait_for_text("Факт: 6.0 / План: 6.0")
        wait_for_text("MANUAL_INPUT")
        time.sleep(2.2)

        # Шаг 8: Завершение приёмки и отправка в 1С
        mark("8. Завершаем приёмку — результат фиксируется в 1С")
        tap_text("Завершить приёмку")
        wait_for_text("Приёмка завершена", timeout_s=15.0)
        time.sleep(2.5)

        # 5. Останавливаем screenrecord
        print("[5/7] Stopping screenrecord and pulling video...", flush=True)
        adb("shell", "pkill", "-2", "screenrecord", check=False)
        time.sleep(2.0)
        if rec_proc and rec_proc.poll() is None:
            rec_proc.terminate()
            rec_proc.wait(timeout=5)

        raw_mp4 = tmpdir / "tsd-emu-raw.mp4"
        adb("pull", "/sdcard/tsd-emu-raw.mp4", str(raw_mp4))
        adb("shell", "rm", "-f", "/sdcard/tsd-emu-raw.mp4", "/sdcard/ui.xml", check=False)

        # 6. Проверяем на стороне BFF, что документ COMPLETED и есть 1С-комит с Смирновой Анной
        print("[6/7] Asserting final state in Warehouse BFF & 1C commit log...", flush=True)
        ov = api_get("/api/v1/admin/overview")
        doc = next(d for d in ov["documents"] if d["docNumber"] == "ПР-EMU-001")
        assert doc["status"] == "COMPLETED", f"Expected COMPLETED, got {doc['status']}"
        commits = [c for c in ov["onecCommits"] if c["doc_number"] == "ПР-EMU-001"]
        assert commits, "No 1C commit recorded for ПР-EMU-001"
        assert "1C-SMIRNOVA" in commits[0]["payload"]["participants"], f"Operator missing from 1C commit: {commits[0]}"
        print(f"  [ASSERT OK] ПР-EMU-001 status=COMPLETED, 1C ref={commits[0]['external_1c_ref']}", flush=True)

        # 7. Сохраняем SRT и прожигаем субтитры через ffmpeg в финальный H.264 MP4
        print("[7/7] Burning Russian subtitles and encoding final MP4 via ffmpeg...", flush=True)
        srt_path = VIDEOS_DIR / "US-02-android-emulator-receiving.srt"
        out_mp4 = VIDEOS_DIR / "US-02-android-emulator-receiving.mp4"
        write_srt(cues, srt_path)

        # Копируем SRT в рабочую папку без двоеточий (или экранируем путь для libass)
        escaped_srt = str(srt_path).replace("\\", "/").replace(":", "\\:")
        vf = (
            f"subtitles='{escaped_srt}':force_style="
            "'FontName=Arial,FontSize=15,PrimaryColour=&H00FFFFFF,BackColour=&H99000000,"
            "BorderStyle=4,Outline=1,Shadow=0,MarginV=28,Alignment=2'"
        )
        subprocess.run(
            [
                "ffmpeg",
                "-y",
                "-i",
                str(raw_mp4),
                "-vf",
                vf,
                "-c:v",
                "libx264",
                "-pix_fmt",
                "yuv420p",
                "-movflags",
                "+faststart",
                str(out_mp4),
            ],
            check=True,
        )
        print(f"\n🎬 Готово! Видео с Android Emulator: {out_mp4} (+ {srt_path})", flush=True)
    finally:
        if rec_proc and rec_proc.poll() is None:
            rec_proc.terminate()
        if bff_proc and bff_proc.poll() is None:
            bff_proc.terminate()
            try:
                bff_proc.wait(timeout=5)
            except Exception:
                bff_proc.kill()
        shutil.rmtree(tmpdir, ignore_errors=True)


if __name__ == "__main__":
    main()
