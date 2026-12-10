@echo off
setlocal
set "IFACE=%~1"
set "NO_PAUSE="
if /I "%~1"=="/nopause" (
    set "NO_PAUSE=1"
    set "IFACE=%~2"
) else if /I "%~2"=="/nopause" (
    set "NO_PAUSE=1"
)
if "%IFACE%"=="" set "IFACE=Wi-Fi"

net session >nul 2>&1
if errorlevel 1 (
    if defined NO_PAUSE (
        powershell -NoProfile -Command "$q=[char]34; Start-Process -FilePath '%~f0' -ArgumentList ('/nopause ' + $q + '%IFACE%' + $q) -Verb RunAs -Wait -WindowStyle Hidden"
    ) else (
        powershell -NoProfile -Command "$q=[char]34; Start-Process -FilePath '%~f0' -ArgumentList ($q + '%IFACE%' + $q) -Verb RunAs"
    )
    exit /b %errorlevel%
)

netsh wlan set autoconfig enabled=yes interface="%IFACE%"
set "RC=%errorlevel%"
if not defined NO_PAUSE (
    netsh wlan show autoconfig
    pause
)
exit /b %RC%
