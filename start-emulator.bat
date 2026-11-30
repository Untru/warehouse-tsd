@echo off
setlocal
set "SDK=%LOCALAPPDATA%\Android\Sdk"
set "EMU=%SDK%\emulator\emulator.exe"
set "ADB=%SDK%\platform-tools\adb.exe"
set "APK=%~dp0android-tsd\app\build\outputs\apk\debug\app-debug.apk"
del /f /q "%USERPROFILE%\.android\avd\tsd_api35.avd\*.lock" 2>nul
echo Starting Android Emulator tsd_api35 on port 5556...
cd /d "%SDK%\emulator"
start "Android Emulator tsd_api35" "%EMU%" -avd tsd_api35 -port 5556 -no-snapshot-load -no-boot-anim -gpu host
echo Waiting for Android boot...
:wait_boot
timeout /t 3 /nobreak >nul
set "BOOT="
for /f "delims=" %%i in ('"%ADB%" -s emulator-5556 shell getprop sys.boot_completed 2^>nul') do set "BOOT=%%i"
if not "%BOOT%"=="1" goto wait_boot
if exist "%APK%" (
  echo Installing latest APK...
  "%ADB%" -s emulator-5556 install -r "%APK%"
)
echo Launching Warehouse TSD app...
"%ADB%" -s emulator-5556 shell am start -n com.warehouse.tsd/.MainActivity
echo Done! Emulator is ready.
timeout /t 5 >nul
