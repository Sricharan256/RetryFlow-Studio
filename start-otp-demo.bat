@echo off
cd /d "%~dp0"
echo LOCAL TEST ONLY - Anyone with Mailpit access can read test codes.
docker start studio-mail || exit /b 1
set SMTP_HOST=127.0.0.1
set SMTP_PORT=1026
set MAIL_TO=demo@retryflow.test
set MAIL_TEST=true
set DEMO_OTP=true
set SMTP_USER=
set SMTP_PASSWORD=
set PORT=8080
java -cp "lib/*" RetryFlow.java
pause
