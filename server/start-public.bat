@echo off
title Trucker CB Public Server
cd /d "%~dp0"

echo [1/2] Starting Trucker CB Signaling Server on port 8080...
start "CB-Node-Server" /min cmd /c "node server.js"

if not exist "%LOCALAPPDATA%\trucker-build-tools\cloudflared.exe" (
    echo Downloading cloudflared for instant public link...
    mkdir "%LOCALAPPDATA%\trucker-build-tools" 2>nul
    curl -L -o "%LOCALAPPDATA%\trucker-build-tools\cloudflared.exe" "https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-windows-amd64.exe"
)

echo [2/2] Opening public tunnel (copy the https://....trycloudflare.com link and replace https:// with wss:// in the app!)
echo.
"%LOCALAPPDATA%\trucker-build-tools\cloudflared.exe" tunnel --url http://localhost:8080
