@echo off
title Convx dev
cd /d "%~dp0"
taskkill /F /FI "WINDOWTITLE eq Convx" >nul 2>&1
call gradlew.bat -p clients/kmp :desktopHost:run --console=plain > "%~dp0run-dev.log" 2>&1
