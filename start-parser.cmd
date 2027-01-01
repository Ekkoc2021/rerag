@echo off
setlocal
cd /d "%~dp0rerag-parser" || exit /b 1
if not exist ".venv\Scripts\python.exe" (
    echo Missing Python environment. Run uv sync --frozen in rerag-parser.
    pause
    exit /b 1
)
".venv\Scripts\python.exe" run_local.py
if errorlevel 1 (
    pause
    exit /b 1
)
