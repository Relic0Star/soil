@echo off
setlocal EnableExtensions DisableDelayedExpansion
pushd "%~dp0" || exit /b 1
set "BRIDGE_JAVA=java"
if defined JAVA_HOME set "BRIDGE_JAVA=%JAVA_HOME%\bin\java.exe"
if defined JAVA17_HOME set "BRIDGE_JAVA=%JAVA17_HOME%\bin\java.exe"
"%BRIDGE_JAVA%" -jar regionforge-setup.jar --java17 >nul 2>&1
if errorlevel 1 (
    echo Java 17 is required. Set JAVA17_HOME to the Java 17 installation folder.
    goto failed
)
if not exist "soil-plugins-installer.jar" goto failed
if not exist "libraries\net\minecraftforge\forge\1.20.1-47.4.32\win_args.txt" (
    "%BRIDGE_JAVA%" -Dfile.encoding=UTF-8 -jar regionforge-setup.jar --install
    if errorlevel 1 goto failed
)
"%BRIDGE_JAVA%" -Dfile.encoding=UTF-8 -jar regionforge-setup.jar --verify
if errorlevel 1 goto failed
"%BRIDGE_JAVA%" -Dfile.encoding=UTF-8 -jar soil-plugins-installer.jar .
if errorlevel 1 goto failed
echo Ready. Review eula.txt and server.properties before running start.bat.
popd
if not defined REGIONFORGE_NOPAUSE pause
exit /b 0
:failed
echo Installation failed. Check the message above. Server was not started.
popd
if not defined REGIONFORGE_NOPAUSE pause
exit /b 1
