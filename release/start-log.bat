@echo off
rem Same as start.bat, except everything the game prints goes to log.txt as well.
rem The [astatine] / [swapchain] / [input] / [viewport] lines name the exact step a driver fails on,
rem so this file is what a rendering report needs. Nothing here changes how the game runs.
setlocal EnableExtensions
cd /d "%~dp0"

if not defined OCB_USERNAME set "OCB_USERNAME=Player"

set "JAVA=java"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA=%JAVA_HOME%\bin\java.exe"

set "ASSETS=%CD%\assets"
if exist "%ASSETS%\indexes\1.7.10.json" goto assets_ready
if exist "%APPDATA%\.minecraft\assets\indexes\1.7.10.json" set "ASSETS=%APPDATA%\.minecraft\assets" & goto assets_ready

echo Downloading the game assets (about 112 MB, only needed once)...
powershell -NoProfile -ExecutionPolicy Bypass -File "tools\download-assets.ps1" -Target "%ASSETS%"
if errorlevel 1 goto assets_failed

:assets_ready
if not exist "game" mkdir "game"
del /q "log.txt" 2>nul
echo.
echo Playing, with everything written to:
echo    %CD%\log.txt
echo Close the game when you are done, then send that file back.
echo.
"%JAVA%" %OCB_JAVA_OPTS% @runtime\java.args Start --username "%OCB_USERNAME%" --gameDir game --assetsDir "%ASSETS%" --uuid 00000000000000000000000000000001 --accessToken 0 --userType legacy --width 854 --height 480 --installationID 00000000-0000-0000-0000-000000000000 --websocketToken 0 --launcherVersion 2026.10.0 %* > "log.txt" 2>&1

echo.
echo Done. log.txt is in this folder. Send it back with a note of what the screen did.
pause
exit /b %ERRORLEVEL%

:assets_failed
echo Could not download the game assets. Check your network connection and run this again.
pause
exit /b 1
