@echo off
setlocal
cd /d "%~dp0"
where java >nul 2>&1
if errorlevel 1 (
  echo Please install Java 17 or later and restart Civic Atlas.
  pause
  exit /b 1
)
java -jar civic-atlas-2.0.0.war --menu
set "RESULT=%ERRORLEVEL%"
pause
exit /b %RESULT%
