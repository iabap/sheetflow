@echo off
setlocal
powershell.exe -NoProfile -File "%~dp0tools\start-isolated.ps1"
if errorlevel 1 pause
