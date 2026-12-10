@echo off
chcp 65001 >nul
title 客户往来询证函生成器 - 关闭此窗口即停止服务
cd /d "%~dp0"
echo.
echo   ============================================
echo    客户往来询证函生成器
echo    正在启动，浏览器会自动打开操作界面...
echo   ============================================
echo.
"%~dp0runtime\python.exe" "%~dp0app\app.py"
if errorlevel 1 (
  echo.
  echo  启动失败，请把上面的错误信息发给制作者。
  pause
)
