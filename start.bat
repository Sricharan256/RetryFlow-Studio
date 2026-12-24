@echo off
cd /d "%~dp0"
java -cp "lib/*" RetryFlow.java
pause
