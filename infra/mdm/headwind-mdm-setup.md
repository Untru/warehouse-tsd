# Развёртывание Headwind MDM (On-Premise) и настройка парка ТСД

## 1. Архитектура контура MDM
* **Сервер:** Linux VM (2 vCPU, 4 GB RAM, 50 GB SSD) в корпоративной сети склада.
* **Стек:** Headwind MDM (Tomcat + PostgreSQL + Nginx reverse proxy с внутренним TLS-сертификатом).
* **Сеть:** открыт порт `443` из Wi-Fi VLAN складских ТСД к MDM-серверу. Доступ в интернет и Google Play Services **не требуются**.

---

## 2. Первичная настройка нового ТСД (Android Enterprise Device Owner через QR)

1. В веб-консоли Headwind MDM создать конфигурацию `TSD-Pilot` (и позже `TSD-Warehouse-All`).
2. Загрузить APK приложения `warehouse-tsd-release.apk` в раздел **Приложения** (автоматическая установка + тихое обновление).
3. Включить **Kiosk Mode (Киоск-режим)**:
   * Главное приложение: `com.warehouse.tsd`;
   * Разрешить системные утилиты при необходимости: настройка Wi-Fi, индикатор батареи;
   * Заблокировать: установку сторонних APK, сброс настроек, USB-передачу файлов (MTP), системный браузер.
4. Сгенерировать **QR-код настройки (QR Enrollment)** с встроенными параметрами складского Wi-Fi (SSID, WPA2/WPA3-Enterprise или PSK) и URL MDM-сервера.
5. На новом (или сброшенном до заводских) ТСД:
   * 6 раз тапнуть по пустой области на приветственном экране Android (`Welcome`);
   * Отсканировать QR-код -> ТСД сам подключится к Wi-Fi, скачает Headwind MDM Launcher, получит права `Device Owner`, поставит складское приложение и применит `AppConfig`.

---

## 3. Managed Configurations (`AppConfig`) — единый APK для всех моделей ТСД

Приложение считывает настройки через стандартный Android `RestrictionsManager` (схема описана в `android-tsd/app/src/main/res/xml/app_restrictions.xml`).

### Примеры профилей `AppConfig` в Headwind MDM

| Параметр | Zebra (DataWedge) | Urovo (DT40/DT50/RT40) | Honeywell (EDA51/52) | Атол Smart / Newland | Bluetooth HID / Клавиатура |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `api_base_url` | `https://tsd-bff.local/api/v1` | `https://tsd-bff.local/api/v1` | `https://tsd-bff.local/api/v1` | `https://tsd-bff.local/api/v1` | `https://tsd-bff.local/api/v1` |
| `scanner_input_mode` | `BOTH_AUTO` | `BOTH_AUTO` | `BOTH_AUTO` | `BOTH_AUTO` | `KEYBOARD_WEDGE` |
| `scanner_intent_action` | `com.warehouse.tsd.SCAN` | `android.intent.ACTION_DECODE_DATA` | `com.honeywell.decode.intent.action.EDIT_DATA` | `nlscan.action.SCANNER_RESULT` | *(пусто)* |
| `scanner_data_extra` | `com.symbol.datawedge.data_string` | `barcode_string` | `data` | `SCAN_BARCODE1` | *(пусто)* |
| `scanner_symbology_extra` | `com.symbol.datawedge.label_type` | `barcode_type` | `codeId` | `SCAN_BARCODE_TYPE_NAME` | *(пусто)* |
| `hid_inter_char_timeout_ms` | `50` | `50` | `50` | `50` | `60` |
| `hid_terminator_key` | `ENTER` | `ENTER` | `ENTER` | `ENTER` | `ENTER` |

> Примечание: в `BOTH_AUTO` приложение слушает **и Broadcast Intent, и клавиатурный HID-ввод** (например, если к Zebra подключили Bluetooth-кольцо в режиме HID), а `DeduplicationGuard` (200 мс) защищает от двойного считывания, если встроенный сканер случайно отправляет и Intent, и клавиатуру одновременно.

---

## 4. Процедура безопасной выкатки обновлений (Staged Rollout)

1. CI/CD собирает подписанный `warehouse-tsd-vX.Y.Z.apk` (один и тот же keystore, строго возрастающий `versionCode`).
2. Новый APK загружается в Headwind MDM и назначается **только группе `TSD-Pilot`** (2–3 терминала старших смен).
3. Проверка на складе в течение 1–2 смен (мониторинг логов/крашей и скорости синка).
4. Назначение версии группе **`TSD-Warehouse-All`** — MDM тихо обновляет приложение в фоновом режиме (желательно в окно пересменки).
5. В случае критического бага в MDM доступен откат (переустановка предыдущего стабильного APK через политику downgrade в режиме Device Owner).
