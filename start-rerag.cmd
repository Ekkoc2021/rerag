@echo off
setlocal
cd /d "%~dp0"
where node.exe >nul 2>&1 || (echo Node.js 22+ is required. & pause & exit /b 1)
where ssh.exe >nul 2>&1 || (echo OpenSSH is required. & pause & exit /b 1)
node.exe scripts\start-ui.mjs --open %1
if errorlevel 1 pause
