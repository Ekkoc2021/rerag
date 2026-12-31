@echo off
setlocal
cd /d "%~dp0"
node scripts\local\package.mjs
if errorlevel 1 exit /b 1
node scripts\scale\local.mjs %*
