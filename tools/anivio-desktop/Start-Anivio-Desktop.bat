@echo off
title Anivio Desktop
cd /d "%~dp0"
if not exist "node_modules\electron" (
    echo Installing Electron (first launch only)...
    call npm install
)
start "" "node_modules\.bin\electron.cmd" .
