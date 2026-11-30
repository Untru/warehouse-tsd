# Warehouse TSD — Рабочая система складской приёмки (Android + BFF + 1С + MDM)

Полноценный рабочий комплекс для склада: сервер **Warehouse BFF** с веб-админкой (заведение пользователей, загрузка приёмок и фото, мониторинг 1С), **веб-терминал ТСД** (Offline-first, совместная приёмка, HID/ручной/Broadcast ввод) и **Android-приложение** (Kotlin + Jetpack Compose + Room + WorkManager + Coil 3 + CameraX/ML Kit + MDM).

## Быстрый старт (запуск за 5 секунд)

Требуется только Python 3.11+ (Pillow опционально — для конвертации фото в WebP).

```powershell
.\start-server.ps1
# или напрямую:
python warehouse-bff\run.py --host 127.0.0.1 --port 8080
```

После запуска откройте в браузере:
* **Админка (заведение пользователей, загрузка приёмок, товары/фото, 1С-комиты):** `http://127.0.0.1:8080/admin`
* **Веб-терминал ТСД (приёмка, оффлайн-режим, HID/ручной/Broadcast):** `http://127.0.0.1:8080/tsd`

### Как проверить полный сценарий
1. В **Админке -> «Пользователи»** заведите 1–2 новых кладовщиков (ФИО, роль, код бейджа, PIN).
2. В **Админке -> «Товары и фото»** при желании добавьте товар и загрузите PNG/JPG фото (автоматически конвертируется в WebP).
3. В **Админке -> «Загрузить приёмку»** создайте накладную через форму или импортируйте из [sample-data/receiving-import.csv](sample-data/receiving-import.csv) / [sample-data/receiving-import.json](sample-data/receiving-import.json).
4. Откройте **2 вкладки `/tsd`** под разными бейджами (например, `EMP-00001` / `1234` и созданным пользователем) -> откройте одну и ту же приёмку -> принимайте товар аппаратным HID-сканером, ручным вводом с клавиатуры или кнопками Broadcast-эмуляции -> проверьте кнопку `OFFLINE` (накопление в Outbox и синхронизацию при возвращении сети) -> нажмите **«Завершить приёмку и отправить в 1С»** и посмотрите сформированный 1С-комит в Админке.

## Запуск автотестов (End-to-End)

```powershell
python -m unittest discover -s warehouse-bff\tests -v
```

## Подключение Android-приложения (`android-tsd/`)

1. Откройте `android-tsd/` в Android Studio (Android SDK 35, JDK 17/21).
2. Для эмулятора Android по умолчанию уже прописан `http://10.0.2.2:8080/api/v1` и `DEV-TSD-TOKEN-001`.
3. Для физического ТСД в Wi-Fi запустите сервер с `--host 0.0.0.0`, а в приложении (на экране входа -> «Настройки сервера / сканера» или через Headwind MDM `AppConfig`) укажите `http://<IP-вашего-ПК>:8080/api/v1`.

## Структура репозитория

* `warehouse-bff/` — рабочий сервер Warehouse BFF (Python + SQLite WAL + Pillow WebP + SSE + Web Admin + Web TSD + E2E-тесты).
* `android-tsd/` — Android-клиент (Broadcast Intent + Keyboard Wedge/HID + ручной ввод + CameraX/ML Kit + GS1 + Room v3 Outbox + WorkManager + MDM `RestrictionsManager`).
* `docs/` — [architecture.md](docs/architecture.md), [roadmap.md](docs/roadmap.md), контракты ([openapi-bff.yaml](docs/contracts/openapi-bff.yaml), [1c-http-services.md](docs/contracts/1c-http-services.md), [database-schema.sql](docs/contracts/database-schema.sql)) и **Postman-коллекция** ([warehouse-tsd.postman_collection.json](docs/postman/warehouse-tsd.postman_collection.json)).
* `qa/` — сквозной Playwright + `ffmpeg` видео-тест ([US-01-receiving-walkthrough.mp4](qa/videos/US-01-receiving-walkthrough.mp4)) и нативный прогон на Android 15 эмуляторе ([US-02-android-emulator-receiving.mp4](qa/videos/US-02-android-emulator-receiving.mp4)).
* `infra/` — [headwind-mdm-setup.md](infra/mdm/headwind-mdm-setup.md) и [docker-compose.yml](infra/docker-compose.yml).
* `sample-data/` — готовые файлы приёмки CSV/JSON и PNG-изображения товаров.
