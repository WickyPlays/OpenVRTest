@echo off
setlocal EnableDelayedExpansion
set "IFACE=%~1"
set "NO_PAUSE="
if /I "%~1"=="/nopause" (
    set "NO_PAUSE=1"
    set "IFACE=%~2"
) else if /I "%~2"=="/nopause" (
    set "NO_PAUSE=1"
)
if "%IFACE%"=="" set "IFACE=Wi-Fi"

set "STATE=unknown"
for /f "delims=" %%L in ('netsh wlan show autoconfig 2^>nul') do (
    set "LINE=%%L"
    echo !LINE! | findstr /I /C:"interface \"%IFACE%\"" >nul
    if not errorlevel 1 (
        echo !LINE! | findstr /I /C:"enabled" >nul
        if not errorlevel 1 (
            set "STATE=enabled"
        ) else (
            echo !LINE! | findstr /I /C:"disabled" >nul
            if not errorlevel 1 (
                set "STATE=disabled"
            )
        )
    )
)

echo %STATE%
if not defined NO_PAUSE pause

if "%STATE%"=="enabled" exit /b 0
if "%STATE%"=="disabled" exit /b 1
exit /b 2
