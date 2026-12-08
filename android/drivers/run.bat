@echo off
call "C:\Program Files\Microsoft Visual Studio\2022\Community\VC\Auxiliary\Build\vcvars64.bat"
cl /nologo /O2 /EHsc /std:c++17 /MT /LD /I"%~dp0include" "%~dp0src\driver_androidhand.cpp" /Fo:"%~dp0driver_androidhand.obj" /Fe:"%~dp0driver_androidhand.dll" /link ws2_32.lib
if errorlevel 1 exit /b 1
copy /Y "%~dp0driver_androidhand.dll" "C:\vr_drivers\androidhand\bin\win64\driver_androidhand.dll"
del /Q "%~dp0driver_androidhand.obj" "%~dp0driver_androidhand.lib" "%~dp0driver_androidhand.exp" 2>nul