@echo off
setlocal EnableExtensions DisableDelayedExpansion
pushd "%~dp0" || exit /b 1
set "RFJAVA="
if defined JAVA17_HOME call :probe "%JAVA17_HOME%\bin\java.exe"
if defined JAVA_HOME call :probe "%JAVA_HOME%\bin\java.exe"
call :probe "%APPDATA%\.minecraft\runtime\java-runtime-beta\bin\java.exe"
call :probe "%APPDATA%\.minecraft\runtime\java-runtime-gamma\windows-x64\java-runtime-gamma\bin\java.exe"
for %%D in ("%ProgramFiles%\Java" "%ProgramFiles%\Eclipse Adoptium" "%ProgramFiles%\Microsoft" "%ProgramFiles%\BellSoft" "%ProgramFiles%\Amazon Corretto") do (
    for /d %%J in ("%%~D\*17*") do call :probe "%%~fJ\bin\java.exe"
)
for /f "delims=" %%J in ('where.exe java.exe 2^>nul') do call :probe "%%~fJ"
if not defined RFJAVA (
    echo [RegionForge] Java 17 required. Set JAVA17_HOME to your Java 17 folder.
    echo https://adoptium.net/temurin/releases/?version=17
    set "RFEXIT=2"
    goto :end
)
echo [RegionForge] Using "%RFJAVA%"
"%RFJAVA%" -Dfile.encoding=UTF-8 -jar regionforge-setup.jar %*
set "RFEXIT=%ERRORLEVEL%"
if not "%RFEXIT%"=="0" goto :end
if /i "%~1"=="--java17" goto :end
if /i "%~1"=="--install" goto :end
if /i "%~1"=="--verify" goto :end
set "RFBYPASS="
if /i "%~1"=="--forge-only" set "RFBYPASS=-Dregionforge.bypass=true"
"%RFJAVA%" @user_jvm_args.txt %RFBYPASS% @libraries/net/minecraftforge/forge/1.20.1-47.4.32/win_args.txt nogui
set "RFEXIT=%ERRORLEVEL%"
:end
popd
if not "%RFEXIT%"=="0" if not defined REGIONFORGE_NOPAUSE pause
exit /b %RFEXIT%
:probe
if defined RFJAVA exit /b 0
if not exist "%~1" exit /b 0
"%~1" -jar regionforge-setup.jar --java17 >nul 2>&1
if not errorlevel 1 set "RFJAVA=%~1"
exit /b 0
