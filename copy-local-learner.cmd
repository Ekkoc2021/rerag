@echo off
setlocal
cd /d "%~dp0"
node.exe scripts\local\clipboard.mjs --learner
if errorlevel 1 pause
