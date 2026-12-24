@echo off
echo ========================================
echo OFPS Backend Restart Script
echo ========================================
echo.

echo Step 1: Stopping current backend server...
echo Please press Ctrl+C in the terminal running the backend server
echo.
pause

echo.
echo Step 2: Checking for Maven...
where mvn >nul 2>&1
if %ERRORLEVEL% NEQ 0 (
    echo Maven not found in PATH!
    echo.
    echo Please do ONE of the following:
    echo.
    echo OPTION A - Use IntelliJ IDEA:
    echo   1. Open the project in IntelliJ IDEA
    echo   2. Right-click on 'pom.xml'
    echo   3. Select 'Maven' -^> 'Reload Project'
    echo   4. Then 'Maven' -^> 'Clean'
    echo   5. Then 'Maven' -^> 'Package' (skip tests)
    echo   6. Run: java -jar target\ofps-backend-0.0.1-SNAPSHOT.jar
    echo.
    echo OPTION B - Install Maven:
    echo   1. Download from: https://maven.apache.org/download.cgi
    echo   2. Extract and add to PATH
    echo   3. Run this script again
    echo.
    pause
    exit /b 1
)

echo Maven found! Proceeding with build...
echo.

echo Step 3: Cleaning and building project...
cd /d "%~dp0"
call mvn clean package -DskipTests

if %ERRORLEVEL% NEQ 0 (
    echo Build failed! Please check the errors above.
    pause
    exit /b 1
)

echo.
echo Step 4: Starting backend server...
echo.
java -jar target\ofps-backend-0.0.1-SNAPSHOT.jar

pause
