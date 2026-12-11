@echo off
title Anivio PC Anime4K Companion
cd /d "%~dp0"

echo Checking Windows Firewall rule for TCP port 8765 (LAN + Hotspot)...
powershell -NoProfile -Command "$open = $false; Get-NetFirewallPortFilter -Protocol TCP -ErrorAction SilentlyContinue | Where-Object { $_.LocalPort -eq '8765' } | ForEach-Object { $r = Get-NetFirewallRule -AssociatedNetFirewallPortFilter $_ -ErrorAction SilentlyContinue; if ($r -and $r.Enabled -eq 'True' -and $r.Direction -eq 'Inbound' -and $r.Action -eq 'Allow' -and ($r.Profile.ToString() -match 'Any|Public')) { $open = $true } }; if (-not $open) { exit 1 }"
if errorlevel 1 (
    echo Requesting Administrator permission once to allow port 8765 on Home LAN and Windows Hotspot...
    powershell -NoProfile -Command "Start-Process cmd -ArgumentList '/c netsh advfirewall firewall delete rule name=\"Anivio PC Companion\" >nul 2>&1 & netsh advfirewall firewall add rule name=\"Anivio PC Companion\" dir=in action=allow protocol=TCP localport=8765 profile=any' -Verb RunAs -Wait"
    netsh advfirewall firewall show rule name="Anivio PC Companion" verbose | findstr /i "Public" >nul 2>&1
    if errorlevel 1 (
        echo [WARNING] Firewall rule for Hotspot was not added. Your iPhone on 192.168.137.1 may be blocked.
        echo           Right-click Start-Anivio-PC-Companion.bat and choose "Run as administrator".
    ) else (
        echo Firewall rule added for LAN and Windows Hotspot ^(TCP port 8765^).
    )
) else (
    echo Firewall OK: TCP port 8765 is open for LAN and Hotspot.
)

echo Starting Anivio PC Anime4K Companion...
python server.py
pause
