<#
.SYNOPSIS
  Сборка, установка на Android Emulator, прогон сценария приёмки через adb
  (Broadcast Intent + клавиатурный ввод) и съёмка видео через adb screenrecord + ffmpeg.

.DESCRIPTION
  Требует установленного Android SDK (adb, emulator), запущенного AVD (Android 11–15)
  и ffmpeg в PATH.
#>
param(
    [int]$BffPort = 8080,
    [string]$OutVideo = "$PSScriptRoot\..\videos\android-emulator-receiving.mp4"
)

$ErrorActionPreference = "Stop"

foreach ($tool in @("adb", "ffmpeg", "python")) {
    if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) {
        throw "Не найдена утилита '$tool' в PATH. Установите Android SDK Platform-Tools (adb) и повторите."
    }
}

$devices = adb devices | Select-String "\tdevice$"
if (-not $devices) {
    throw "Нет подключённого Android Emulator / ТСД. Запустите эмулятор (emulator -avd <name>) и повторите."
}

$repoRoot = Resolve-Path "$PSScriptRoot\..\.."
$outDir = Split-Path -Parent $OutVideo
New-Item -ItemType Directory -Force -Path $outDir | Out-Null

# 1. Запускаем Warehouse BFF в фоне и пробрасываем порт на эмулятор
Write-Host "[1/6] Запуск Warehouse BFF на 127.0.0.1:$BffPort и adb reverse..." -ForegroundColor Cyan
$tempData = Join-Path $env:TEMP "warehouse-android-demo-$([guid]::NewGuid().ToString('N').Substring(0,8))"
$bffProc = Start-Process -FilePath "python" -ArgumentList @(
    "$repoRoot\warehouse-bff\run.py", "--host", "127.0.0.1", "--port", "$BffPort",
    "--db", "$tempData\warehouse.db", "--media", "$tempData\media"
) -PassThru -WindowStyle Hidden

try {
    Start-Sleep -Seconds 2
    adb reverse "tcp:$BffPort" "tcp:$BffPort" | Out-Null

    # 2. Заводим пользователя и загружаем приёмку через REST API BFF
    Write-Host "[2/6] Создание кладовщика и загрузка приёмки ПР-EMU-001..." -ForegroundColor Cyan
    $base = "http://127.0.0.1:$BffPort"
    Invoke-RestMethod -Method Post -Uri "$base/api/v1/admin/operators" -ContentType "application/json" -Body (@{
        displayName = "Смирнова Анна"
        role = "SHIFT_LEAD"
        badgeCode = "EMP-77701"
        pin = "4321"
        external1cId = "1C-SMIRNOVA"
    } | ConvertTo-Json) | Out-Null

    Invoke-RestMethod -Method Post -Uri "$base/api/v1/admin/receiving/import" -ContentType "application/json" -Body (@{
        docNumber = "ПР-EMU-001"
        counterpartyName = "ООО ЭмуляторПоставка"
        allowUnexpectedSku = $true
        allowOverReceipt = $false
        lines = @(
            @{ lineId = "1"; skuId = "SKU-001"; expectedCellId = "CELL-A01"; plannedQty = 10 },
            @{ lineId = "2"; skuId = "SKU-002"; expectedCellId = "CELL-B03"; plannedQty = 2 }
        )
    } | ConvertTo-Json -Depth 5) | Out-Null

    # 3. Сборка и установка APK (если gradlew присутствует)
    $apkPath = "$repoRoot\android-tsd\app\build\outputs\apk\debug\app-debug.apk"
    if (Test-Path "$repoRoot\android-tsd\gradlew.bat") {
        Write-Host "[3/6] Сборка debug APK..." -ForegroundColor Cyan
        Push-Location "$repoRoot\android-tsd"
        .\gradlew.bat assembleDebug
        Pop-Location
    }
    if (Test-Path $apkPath) {
        Write-Host "[3/6] Установка APK на эмулятор..." -ForegroundColor Cyan
        adb install -r $apkPath | Out-Null
    } else {
        Write-Warning "APK не найден по пути $apkPath — предполагается, что com.warehouse.tsd уже установлен на эмуляторе."
    }

    # 4. Запуск записи экрана на эмуляторе и старт приложения
    Write-Host "[4/6] Старт записи экрана (adb screenrecord) и запуск приложения..." -ForegroundColor Cyan
    $recProc = Start-Process -FilePath "adb" -ArgumentList @("shell", "screenrecord", "--bit-rate", "4000000", "/sdcard/tsd-raw.mp4") -PassThru -WindowStyle Hidden
    Start-Sleep -Seconds 1

    adb shell am start -n "com.warehouse.tsd/.MainActivity" | Out-Null
    Start-Sleep -Seconds 2

    # 5. Симуляция аппаратного Broadcast Intent (бейдж -> товары) и клавиатурного ввода
    Write-Host "[5/6] Отправка Broadcast Intent и клавиатурного ввода..." -ForegroundColor Cyan
    adb shell am broadcast -a com.warehouse.tsd.SCAN --es com.symbol.datawedge.data_string "EMP-77701" | Out-Null
    Start-Sleep -Seconds 2
    # Вход и сканирование товаров (Broadcast Intent + Keyboard Wedge)
    adb shell am broadcast -a com.warehouse.tsd.SCAN --es com.symbol.datawedge.data_string "14607001234564" --es com.symbol.datawedge.label_type "EAN128" | Out-Null
    Start-Sleep -Seconds 2
    adb shell am broadcast -a com.warehouse.tsd.SCAN --es com.symbol.datawedge.data_string "]d2010460700987654321SN001" --es com.symbol.datawedge.label_type "DATAMATRIX" | Out-Null
    Start-Sleep -Seconds 2
    # Пример клавиатурного ввода (HID / Keyboard Wedge)
    adb shell input text "4607009876543" | Out-Null
    adb shell input keyevent 66 | Out-Null
    Start-Sleep -Seconds 3

    # 6. Завершение записи и перекодирование через ffmpeg
    Write-Host "[6/6] Финализация видео через ffmpeg..." -ForegroundColor Cyan
    adb shell pkill -2 screenrecord | Out-Null
    Start-Sleep -Seconds 2
    if (-not $recProc.HasExited) { $recProc.WaitForExit(5000) | Out-Null }

    $rawLocal = Join-Path $tempData "tsd-raw.mp4"
    adb pull /sdcard/tsd-raw.mp4 $rawLocal | Out-Null
    adb shell rm -f /sdcard/tsd-raw.mp4 | Out-Null

    ffmpeg -y -i $rawLocal -c:v libx264 -pix_fmt yuv420p -movflags +faststart $OutVideo
    Write-Host "Готово! Видео сохранено: $OutVideo" -ForegroundColor Green
}
finally {
    if ($bffProc -and -not $bffProc.HasExited) {
        Stop-Process -Id $bffProc.Id -Force
    }
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $tempData
}
