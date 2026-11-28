# Run locally and deploy the authentication fix

## What changed

See DEBUG-REPORT.md for findings, affected files and verification limits. The production callback default remains:

`https://salesforce-crud-61no.onrender.com/login/oauth2/code/salesforce`

The custom redirect-URI encoding resolver is retained. `SALESFORCE_REDIRECT_URI` is an optional override for localhost; leave it unset on the existing Render service to keep the current production callback.

## Local setup on a Mac

1. Open Terminal. Type `cd `, drag the extracted **project folder** into Terminal, then press Return. Do not drag a JAR into `cd`.
2. Run `java -version`. Use JDK 21 or a compatible newer JDK. If multiple JDKs are installed, select Java 21 with:
   ```bash
   export JAVA_HOME=$(/usr/libexec/java_home -v 21)
   export PATH="$JAVA_HOME/bin:$PATH"
   ```
3. In Salesforce Setup, open the existing **External Client App** OAuth configuration. Keep the current production callback, and add this exact local callback to the allowed callback URLs:
   `http://localhost:8080/login/oauth2/code/salesforce`
   Keep the application's existing API/refresh-token scope and client policies. Do not replace the production callback with localhost.
4. Set configuration in this Terminal. Enter credentials at the private prompts below; their values are not typed into shell history:
   ```bash
   read -r 'SALESFORCE_CLIENT_ID?Salesforce client ID: '
   read -rs 'SALESFORCE_CLIENT_SECRET?Salesforce client secret: '
   export SALESFORCE_CLIENT_ID SALESFORCE_CLIENT_SECRET
   export SALESFORCE_REDIRECT_URI=http://localhost:8080/login/oauth2/code/salesforce
   ```
   These prompt commands use macOS's default zsh. Do not send these values to anyone or save them in tracked files.
5. Run the build and tests:
   ```bash
   chmod +x mvnw
   ./mvnw clean verify
   ```
   Tests use their own `test` profile, dummy credentials and a local mock Salesforce server. No real Salesforce records are changed by these tests.
6. Start the executable app:
   ```bash
   java -jar target/salesforce-crud-0.0.1-SNAPSHOT.jar
   ```
7. Open **http://localhost:8080/**. Use the same `localhost` hostname throughout login; do not switch to `127.0.0.1` mid-flow because the session cookie belongs to its hostname. Keep Terminal running.

A clone/ZIP does not carry Render environment variables or an authenticated Salesforce session. Configure each machine separately. No local database is required: real employee/customer records remain in Salesforce.

## Manual acceptance checks with your Salesforce org

1. Open a private/incognito browser window. Landing screen should offer **Log in to Salesforce**, with CRUD controls disabled. It must not fetch protected records until connected.
2. Click Login. Complete Salesforce authentication/consent. Return to `/`, and confirm records load.
3. Try all five dropdown objects. Create **fictional test records only**, edit them, check they reload, and delete only your test records. Required fields/picklist values/validation rules depend on your org. Successful creates return 201; updates/deletes usually 204.
4. Scroll after 20 records. Confirm the next batch loads. Rapidly switch Account -> Contact while loading; the table must end on Contact data.
5. Click Logout. This is a regular CSRF-protected form POST, followed by a page redirect. The signed-out screen must appear without a red failed-fetch message.
6. In browser developer tools, a signed-out request to `/api/salesforce/records/Account` should return JSON **401**, with no Location redirect. You can also test:
   ```bash
   curl -i 'http://localhost:8080/api/salesforce/records/Account?limit=20&offset=0'
   ```
7. Refresh after logout. No records should be shown and no record request should be made. Sign in again; records should return. Logout never deletes Salesforce records.
8. Test two open tabs: logout in one; the next API operation in the other must show the login prompt instead of a CORS/fetch failure.
9. Revoke the application's authorization using a disposable test user if you want to exercise reauthorization. The next rejected API request should offer login. Do not revoke an account used by others.

Logout ends **this application's session** and removes its stored authorized client. It does not log the browser out of Salesforce globally. Salesforce's existing SSO cookie may let the next login succeed without another password prompt; that is normal.

## Redeploy your existing Render service

1. Run `./mvnw clean verify` locally and inspect `git diff`. Do not stage credentials, `.env`, logs or `target/`.
2. Commit and push the changed source, tests and docs to the repository connected to your Render service. Use explicit paths or inspect `git status` carefully before staging.
3. In Render, open the existing `salesforce-crud-61no` service. Keep the **Docker** deployment with the existing Dockerfile; do not create a Static Site. Its entrypoint already reads Render's `PORT`.
4. Verify that `SALESFORCE_CLIENT_ID` and `SALESFORCE_CLIENT_SECRET` still have the existing correct private values. This fix does not change either credential. Leave `SALESFORCE_REDIRECT_URI` unset, or set it to the existing production callback shown above. Never leave the localhost callback as Render's override.
5. Verify that Salesforce's External Client App allows the exact production callback. Also check the user's app access and object permissions if Salesforce rejects consent or a CRUD request.
6. Use **Manual Deploy -> Deploy latest commit** if automatic deploy is disabled. Wait for the deploy to become live. The existing Dockerfile skips tests during image packaging, so step 1 is important.
7. Open https://salesforce-crud-61no.onrender.com/ in a fresh private window. Repeat the manual checks above using the production hostname. Check Render runtime logs for errors. Do not enable OAuth TRACE logging or share full tokens/authorization URLs.
8. An unauthenticated request should now return JSON 401:
   ```bash
   curl -i 'https://salesforce-crud-61no.onrender.com/api/salesforce/records/Account?limit=20&offset=0'
   ```

Render free services can sleep after inactivity or restart. Sessions and authorized clients in this application are in process memory, so a restart loses them and can interrupt an OAuth flow already in progress. Reopen the app and start login again. Salesforce records remain intact. Persistent/shared sessions and token storage would be a separate infrastructure change.

## Optional browser regression suite

`./mvnw clean verify` is the required Java build. For additional real-page UI checks, the included script uses Node.js and Playwright with mocked Salesforce responses:

```bash
npm install --no-save --package-lock=false playwright
npx playwright install chromium
node scripts/auth-ui.test.cjs
```

Alternatively set `CHROME_PATH` to an installed Chrome executable. The script covers signed-out startup, CRUD/CSRF, logout navigation, scroll pagination, object races, logout during loading, 401 recovery and real network-error copy. `node_modules/` must not be committed.

## Official references

- [Spring Security logout](https://docs.spring.io/spring-security/reference/7.0/servlet/authentication/logout.html)
- [Spring Security authorized clients](https://docs.spring.io/spring-security/reference/7.0/servlet/oauth2/client/authorized-clients.html)
- [Render free-service limitations](https://render.com/docs/free)
