@echo off
title AgriShield Launcher
echo Starting AgriShield services in a single window with tabs...

:: This command opens Windows Terminal and creates 4 tabs, each running a specific service
wt -w 0 nt -d "C:\minio" cmd /k "minio.exe server C:\minio\data --console-address :9001" ^
; nt -d "C:\agrishield\backend\ml_service" cmd /k "python -m uvicorn main:app --host 0.0.0.0 --port 8000" ^
; nt -d "C:\agrishield\frontend" cmd /k "npm run dev" ^
; nt cmd /k "cloudflared tunnel --url http://localhost:5173"

echo.
echo Done! 
echo 1. Look at the Cloudflare tab to get your public URL.
echo 2. Open IntelliJ and start the Spring Boot backend manually.
pause