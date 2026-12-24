# RetryFlow Studio

RetryFlow Studio is a Java 21 and React application for scheduling background jobs, tracking retries and investigating failed tasks. The dashboard shows each attempt, its result and the jobs waiting on it.

## Quick start

Install a full JDK 21 and Git. The React build and Java libraries are included.

```sh
git clone https://github.com/Sricharan256/RetryFlow-Studio.git
cd RetryFlow-Studio
java -cp "lib/*" RetryFlow.java
```

Open [the dashboard](http://127.0.0.1:8080), register and save your recovery key. Use **New job → Recovery** with three retries. The first two attempts fail by design. The third succeeds, and the dashboard records a recovered job.

## How jobs run

- A SQL dispatcher selects due jobs whose prerequisites have completed. Workers claim jobs with a time-limited lease.
- Failed jobs retry with exponential backoff and jitter. The dead-letter view lists jobs that exhausted their attempts.
- The React dashboard polls for updates and exports job data to CSV or PDF.
- H2 provides local storage. PostgreSQL supports separate worker processes. Mailpit is optional for email tests.

This project is a local demonstration. Keep it on loopback and use test data.

## Windows setup

1. Stop any old server on port 8080 with Ctrl+C. Open the cloned repository in VS Code.
2. Check java -version and javac -version. Install a full JDK 21 if needed. Run .\start.bat in PowerShell or double-click start.bat. Leave the terminal open.
3. Open http://127.0.0.1:8080 and choose Create account. Stay on that hostname. The first account controls local worker slots. Save the recovery key privately. It appears once. Forgot password accepts your username, key and new password. A reset replaces the key and signs out other sessions. For email recovery, verify your address before signing out.
4. Stop with Ctrl+C. Run the same command to restart. For a different port, set $env:PORT="8082" before starting.

The React bundle and Java dependencies are included. No Docker or npm is required for ordinary use. On Linux/macOS run java -cp "lib/*" RetryFlow.java from Studio.

## Try a workflow

- Choose New job, name it Collect data, choose Recovery and keep three retries. Schedule. The first two attempts simulate outages. The next attempt succeeds. Expand the row for timestamps and results.
- Create a Words task with input "hello world". Expand Wait for other jobs and select Collect data. Add up to 12 prerequisites. All must complete. Only existing jobs belonging to you are selectable, which prevents cycles. A dead or cancelled parent blocks its children until it succeeds. Retry the parent or cancel the children. Dependencies control timing only. Tasks do not pass data to each other.
- Set Total runs to 3 and interval to 10 seconds for a finite repeating schedule. Each occurrence is a separate row created up front. Maximum 30 runs, spaced 5 seconds to 7 days apart. Cancel individual runs separately. Delay is 0–86400 seconds.
- Failure always fails. Zero retries sends it straight to Dead after one attempt. Retry now restarts the attempt budget. SHA-256 hashes UTF-8 text. Words counts whitespace-separated words.
- The admin can add or remove slots (0–6) in the sidebar. Zero pauses new claims. Running work finishes normally. The server starts with two slots each time. Workers are local Java threads. Slot indicators are sampled every two seconds, so quick jobs may finish between updates.
- Dashboard charts and CSV/PDF cover the latest 200 jobs for your account, including when a filter is selected. Success rate is completed divided by completed plus dead. Recovered counts completed jobs with multiple attempts. The PDF shortens titles and replaces non-ASCII characters. Use CSV for Unicode.

## Storage and execution

Studio uses studio.mv.db in this directory. The original jobs.mv.db stays separate. There is no automatic import. Back up Studio after stopping it. Never publish database files, SMTP secrets or recovery keys.
For optional PostgreSQL, set DB_URL (jdbc:postgresql://localhost:5432/retryflow), DB_USER and DB_PASSWORD for a database where the account can create tables. Start the main server first. For more processes on that same PostgreSQL database use java -cp "lib/*" RetryFlow.java worker with the same environment. Local controls only affect the web process. Additional processes have their own slots.

The SQL dispatcher checks every 500 ms. Indexed status, due, account and dependency lookups help selection. Each five minutes overdue adds one priority level. Conditional updates claim jobs with a 30-second lease. Retries use 3, 6, 12... seconds plus up to 749 ms of jitter. A crash can repeat side effects. Use only test data.

## Email and password recovery

See [OTP setup](OTP.txt) for configuration. With the local Mailpit container below, run `start-otp-demo.bat` instead of `start.bat` to test OTP. Use **Recovery email** to verify an address, then sign out and select **Forgot password? → Use email OTP**. Codes expire after ten minutes. Anyone with access to the test inbox can read the codes. Use disposable accounts.

## Optional email

The email task and terminal notifications use one operator-configured test inbox shared by all users. Both are off by default. For a local demo with Docker Desktop, stop Studio first and run in PowerShell:

    docker run -d --name studio-mail -p 127.0.0.1:1026:1025 -p 127.0.0.1:8026:8025 axllent/mailpit
    $env:SMTP_HOST="127.0.0.1"
    $env:SMTP_PORT="1026"
    $env:MAIL_TO="demo@retryflow.test"
    $env:MAIL_TEST="true"
    .\start.bat

Open http://127.0.0.1:8026 and schedule Email. To reuse that container later run docker start studio-mail and set the variables again. MAIL_TEST disables TLS and is for a local test server only. Leave SMTP credentials unset during local tests. For a STARTTLS test service, unset MAIL_TEST and supply SMTP_HOST, SMTP_PORT, SMTP_USER, SMTP_PASSWORD, MAIL_FROM and MAIL_TO. Use the same settings on all workers. Status notifications are best effort and can be lost during overload or shutdown. This demo has open registration, local HTTP and plaintext job inputs. Keep it on loopback.

## Development

Edit App.jsx or web/style.css. After JSX changes run:

    npm ci
    npx esbuild App.jsx --bundle --minify --outfile=web/app.js

Run python test.py against a fresh, idle test instance. Tests create two accounts and sample jobs and adjust worker slots if the test account is the first account. Use a separate test folder. The JDBC drivers and Gson are bundled alongside Spring Security Crypto, Spring JCL, PDFBox, FontBox and Jakarta Mail and Activation. See the JAR metadata for dependency notices.
