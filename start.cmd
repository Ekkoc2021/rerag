@echo off
setlocal
cd /d "%~dp0"
where node.exe >nul 2>&1 || (echo Node.js 22.13+ is required. & pause & exit /b 1)
pushd rerag-admin
if not exist node_modules\.bin\vite.cmd (
  call npm ci
  if errorlevel 1 goto failed
)
node.exe ..\scripts\academy\fresh.mjs
if errorlevel 1 (
  call npm run academy:build
  if errorlevel 1 goto failed
)
popd
if /I "%~1"=="--idea" (
  node.exe scripts\start-ui.mjs --open --learn --local --idea
  if errorlevel 1 pause
  exit /b
)
if /I "%~1"=="--offline" (
  node.exe scripts\start-ui.mjs --open --learn --offline
) else if exist ".m2\local\ready" (
  node.exe scripts\local\package.mjs
  if errorlevel 1 (
    pause
    exit /b 1
  )
  node.exe scripts\start-ui.mjs --open --learn --local
) else (
  where ssh.exe >nul 2>&1 || (echo OpenSSH is required for the legacy HA version. & pause & exit /b 1)
  node.exe scripts\start-ui.mjs --open --learn
)
if errorlevel 1 pause
exit /b
:failed
popd
echo Check Node.js, npm and the build output above.
pause
exit /b 1
