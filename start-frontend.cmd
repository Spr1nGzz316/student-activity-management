@echo off
setlocal
cd /d "%~dp0frontend"
if not exist node_modules\.bin\vite.cmd (
  call npm.cmd ci
  if errorlevel 1 exit /b 1
)
call npm.cmd run dev
if errorlevel 1 pause
