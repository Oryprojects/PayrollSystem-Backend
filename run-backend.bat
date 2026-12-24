@echo off
cd /d "c:\Users\venka\.gemini\antigravity-ide\scratch\OFPS\backend"
echo Starting OFPS Backend...
call mvnw.cmd spring-boot:run -Dspring-boot.run.profiles=local > start.log 2>&1
echo Backend exited with code %ERRORLEVEL%
