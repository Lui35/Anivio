@echo off
title Anivio Desktop
cd /d "%~dp0"
if exist "node_modules\electron\dist\electron.exe" goto launch
echo Installing Electron for first launch...
call npm install
if errorlevel 1 (
    pause
    exit /b 1
)
:launch
start "" "%~dp0node_modules\electron\dist\electron.exe" "%~dp0"
