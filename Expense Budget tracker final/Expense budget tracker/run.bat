@echo off
cd /d "%~dp0"
javac -d out src\com\tracker\*.java
if errorlevel 1 (
  echo Compile failed - see the errors above.
  pause
  exit /b 1
)
java -cp out com.tracker.WebApp
pause
