@echo off
setlocal
pushd "%~dp0"
if not exist "LiuXin-arm64-Release.apk" if exist "..\outputs\LiuXin-arm64-Release.apk" cd ..\outputs
set "ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
if not exist "%ADB%" set "ADB=adb.exe"
set "APK=LiuXin-arm64-Release.apk"
powershell.exe -NoProfile -NonInteractive -Command "$ErrorActionPreference='Stop'; $expected=((Get-Content -LiteralPath ($env:APK+'.sha256') -Raw) -split '\s+')[0]; if ((Get-FileHash -LiteralPath $env:APK -Algorithm SHA256).Hash -ne $expected) {exit 1}"
if errorlevel 1 (
  echo Checksum missing or invalid. Installation stopped.
  goto error
)
echo Connect one USB phone and authorize USB debugging on its screen.
"%ADB%" -d install -r "%APK%"
if errorlevel 1 goto error
"%ADB%" -d shell am start -n cc.norns.attention/cn.com.omnimind.bot.activity.LauncherActivity
if errorlevel 1 goto error
echo Installed. Choose optional permissions inside the app.
popd
pause
exit /b 0
:error
echo Setup incomplete. No existing app was uninstalled.
popd
pause
exit /b 1
