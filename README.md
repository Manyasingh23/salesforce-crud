# Salesforce CRUD Manager

A web app that creates, reads, updates and deletes records on five Salesforce standard objects (Account, Opportunity, Lead, Contact and Case) without using the Salesforce interface. Sign-in uses OAuth 2.0 through a Salesforce External Client App, and every Salesforce call uses that OAuth access token.

**Live app:** https://salesforce-crud-61no.onrender.com/
(Render's free tier sleeps when idle, so the first visit can take up to a minute.)

## Features

| Assignment requirement | Where it is |
|---|---|
| Login button for Salesforce | **Log in to Salesforce** in the header (OAuth 2.0 authorization code flow with PKCE) |
| Dropdown with Account, Opportunity, Lead, Contact, Case | **Select Salesforce Object** |
| Fields change with the selected object (5–10) | 5 table columns per object; 5–7 fields in the create/edit form; 8–10 in View |
| Pagination: 20 at a time, next 20 when you scroll to the end | Infinite scroll (also a **Load 20 More** button) |
| Buttons to view, update and delete records | **View**, **Edit** and **Delete** on every row, plus **+ Create Record** |
| Deployed on a free host | Render (Docker) |

Also included: logout, CSRF protection on all writes, and a clear sign-in prompt when the Salesforce session expires. Salesforce validation errors are shown as messages on the page.

## Tech stack

- **Backend:** Java 21, Spring Boot 4, Spring Security OAuth2 Client
- **Frontend:** a single HTML/JavaScript page with no framework (`src/main/resources/static/index.html`)
- **Salesforce:** REST API v60.0 (SOQL queries and sObject create/update/delete)
- **Hosting:** Render, built from the `Dockerfile`

## How it works

1. **Log in** sends you to Salesforce's OAuth authorize page for the External Client App.
2. Salesforce redirects back to `/login/oauth2/code/salesforce`. Spring exchanges the code for tokens and keeps them on the server; the browser never sees them.
3. The page calls `/api/salesforce/records/{object}`. The server adds the access token and calls Salesforce:
   - `GET ?limit=20&offset=N` runs a SOQL query, 20 records per page
   - `POST` creates a record, `PATCH /{id}` updates one, `DELETE /{id}` deletes one
4. Only the five supported objects and valid 15/18-character record IDs are accepted.

## Run locally

Requirements: Java 21 and a Salesforce External Client App that allows the callback URL
`http://localhost:8080/login/oauth2/code/salesforce`.

```bash
export SALESFORCE_CLIENT_ID=...        # External Client App consumer key
export SALESFORCE_CLIENT_SECRET=...    # consumer secret
export SALESFORCE_REDIRECT_URI=http://localhost:8080/login/oauth2/code/salesforce
./mvnw clean verify
java -jar target/salesforce-crud-0.0.1-SNAPSHOT.jar
```

Then open http://localhost:8080/.

## Tests

- `./mvnw clean verify` runs 23 Java tests: the login flow, logout, CSRF, token refresh and expiry, and CRUD routing for all five objects, against a mocked Salesforce.
- `node scripts/auth-ui.test.cjs` runs 7 browser tests with Playwright and mocked responses. See `deployment.md`.

See `deployment.md` for the Render setup.
