@echo off
setlocal
cd /d "%~dp0backend"
for %%I in ("%~dp0..\..") do if exist "%%~fI\bin\javac.exe" set "JAVA_HOME=%%~fI"
call mvnw.cmd spring-boot:run
if errorlevel 1 pause
