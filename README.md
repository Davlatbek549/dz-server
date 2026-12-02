# dz-server

Backend for the [DZ](../DZ) Kotlin Multiplatform book app. Self-hosted: DZ owns its own user
accounts and user data, with no third-party backend-as-a-service in between.

## Stack

- Kotlin 2.3.21 on Java 21
- Spring Boot 4.1.0 — Web MVC, Security, Data JPA, Validation, Actuator
- PostgreSQL 17, schema managed by Flyway
- Gradle (Kotlin DSL)

> Spring Boot 4 renamed several starters (`spring-boot-starter-webmvc`, not `-web`) and moved to
> Jackson 3 under the `tools.jackson` group. Dependency snippets from Boot 3 tutorials will not
> resolve as written.

## Project structure

Package by feature, then by layer. Each feature module owns its whole vertical slice:

```text
com.example.dz.server
├── auth/          controller · service · repository · dto · mapper · entity · exception
├── users/         same layers
├── books/         (M2+) …
└── common/        cross-cutting config and error handling
```

Two rules keep it predictable:

- **The layer folders are the default**, even when one holds a single file. Uniformity across a
  dozen modules is worth more than saving a directory level in the small ones.
- **A named sub-package is allowed when files form a unit the layers don't describe.** `auth/jwt`
  is the current example: a filter, a `@Configuration` and a `@ConfigurationProperties` class have
  no home among the layers, and only make sense together.

## Running locally

Start Postgres:

```bash
docker compose up -d
```

Then run the server:

```bash
./gradlew bootRun
```

It listens on <http://localhost:8080>.

| Endpoint | Auth | Purpose |
| --- | --- | --- |
| `POST /api/v1/auth/signup` | public | Create an account, returns a session |
| `POST /api/v1/auth/login` | public | Exchange credentials for a session |
| `POST /api/v1/auth/refresh` | public | Exchange a refresh token for a new session |
| `POST /api/v1/auth/logout` | bearer | Revoke the session (all sessions if no body) |
| `GET /api/v1/auth/me` | bearer | The authenticated user |
| `GET /api/v1/users/me` | bearer | The caller's profile |
| `PUT /api/v1/users/me` | bearer | Replace the caller's editable profile |
| `DELETE /api/v1/users/me` | bearer | Delete the account and everything it owns (allowed while unverified) |
| `GET /api/v1/users/{id}` | bearer | Another reader's profile, as far as its visibility allows (see below) |
| `POST /api/v1/users/me/email/change` | bearer | Mail a code to a new address (`newEmail`, `currentPassword`; allowed while unverified) |
| `POST /api/v1/users/me/email/change/confirm` | bearer | Spend that code and move the account to the new address (allowed while unverified) |
| `PUT /api/v1/users/me/avatar` | bearer | Upload the profile photo (multipart part `image`, square) |
| `DELETE /api/v1/users/me/avatar` | bearer | Remove the profile photo |
| `PUT /api/v1/users/me/banner` | bearer | Upload the banner (multipart part `image`, 3:1) |
| `DELETE /api/v1/users/me/banner` | bearer | Remove the banner |
| `GET /files/**` | public | Stored photos, when storage is `local`; 404 `NotFound` otherwise |
| `GET /api/v1/library/books` | bearer | The caller's library, newest first |
| `GET /api/v1/library/books/continue-reading` | bearer | Most recent part-read book, or `204` |
| `GET /api/v1/library/books/{bookId}` | bearer | One book from the caller's library |
| `PUT /api/v1/library/books/{bookId}` | bearer | Add the book, or refresh its stored snapshot |
| `PATCH /api/v1/library/books/{bookId}` | bearer | Update reading progress and/or favourite |
| `DELETE /api/v1/library/books/{bookId}` | bearer | Remove the book from the library |
| `GET /api/v1/collections` | bearer | The caller's collections, with their books |
| `GET /api/v1/collections/{collectionId}` | bearer | One collection |
| `PUT /api/v1/collections/{collectionId}` | bearer | Create or replace it, membership included |
| `DELETE /api/v1/collections/{collectionId}` | bearer | Delete it and its membership |
| `GET /api/v1/ping` | public | Liveness smoke test — routing, security chain, JSON |
| `GET /actuator/health` | public | Health, including database connectivity |
| everything else | bearer | 401 until authenticated |

The database must be running before the server starts — Spring Data JPA fails fast without a
reachable datasource.

## Authentication

Sessions use two tokens:

- an **access token** (JWT, 15 minutes) sent as `Authorization: Bearer <token>` on every request
- a **refresh token** (opaque, 30 days) exchanged at `/auth/refresh` for a new pair

Access tokens are stateless and cannot be withdrawn once signed, which is why they are short-lived.
Refresh tokens are rows in `refresh_tokens`, so logout can revoke them; only a SHA-256 hash is
stored. Each refresh **rotates** the token — using one invalidates it, so a stolen copy stops
working the next time the real client refreshes.

One exception: if the answer to a refresh never reaches the app (it was paused mid-request, or
gave up while Render was waking), the app still holds the old token. That old token may refresh
once more while the replacement it never received is unused and the rotation is under
`dz.jwt.refresh-reuse-window` old (24h). The unused replacement is withdrawn, so one copy of the
session carries on. Once the replacement has been used, or logout or a password reset revoked
it, the old token is refused as before.

Passwords are hashed with BCrypt and never returned by any endpoint.

### Client contract

Paths and payloads match the app's existing `KtorAuthApi` and `AuthResponseDto`, so switching the
app over is a change to `ApiConfig.baseUrl` and nothing else. `AuthResponse` also carries
`refreshToken`, which the app stores and spends at `/auth/refresh`, and `expiresIn`, which it
still ignores (`ignoreUnknownKeys = true`) because renewal is driven by a 401 rather than a clock.

Errors come back as `{"code": "...", "message": "...", "fieldErrors": {...}}`, where `code` is one
of `InvalidCredentials`, `EmailAlreadyInUse`, `InvalidEmail`, `WeakPassword`, `UserDisabled`,
`TooManyAttempts`, `Unknown` — the exact names in the app's `AppError.AuthReason`.

`KtorAuthApi` reads `code` off the error body and throws `AuthBackendException`, so the app's
sign-in screens can tell a duplicate email from a wrong password. A code it does not recognise
falls back to `runRemote`'s status-code mapping.

## Configuration

[`application.yaml`](src/main/resources/application.yaml) reads from environment variables and
falls back to local development defaults:

| Variable | Default |
| --- | --- |
| `DZ_DB_URL` | `jdbc:postgresql://localhost:5432/dz` |
| `DZ_DB_USER` | `dz` |
| `DZ_DB_PASSWORD` | `dz_local_password` |
| `DZ_SERVER_PORT` | `8080` |
| `DZ_JWT_SECRET` | a development placeholder |
| `DZ_RESEND_API_KEY` | empty — mail is logged, not sent |
| `DZ_MAIL_FROM` | `dz <noreply@mail.dzreader.com>` |
| `DZ_STORAGE_TYPE` | `local` (`none` under the `prod` profile) |
| `DZ_STORAGE_DIR` | `data/uploads` (git-ignored) |
| `DZ_STORAGE_PUBLIC_URL` | `http://localhost:8080/files`; use `http://10.0.2.2:8080/files` for the Android emulator |
| `DZ_S3_ENDPOINT` | empty; required when `DZ_STORAGE_TYPE` is `s3` |
| `DZ_S3_BUCKET` | empty; required when `DZ_STORAGE_TYPE` is `s3` |
| `DZ_S3_REGION` | `auto`, which is what R2 expects |
| `DZ_S3_ACCESS_KEY_ID` | empty; required when `DZ_STORAGE_TYPE` is `s3` |
| `DZ_S3_SECRET_ACCESS_KEY` | empty; required when `DZ_STORAGE_TYPE` is `s3` |

`DZ_JWT_SECRET` signs every access token — anyone holding it can mint a token for any account. It
must be at least 32 bytes, and production must override the default.

The defaults are for local development only. Production supplies real values through the
environment; `.env` files are git-ignored.

## Email verification

Sign-up mails a six-digit code and the app opens its code screen. `POST /auth/verify` spends the
code and marks the address verified; `POST /auth/verify/resend` sends another. Both are public,
because they are reached while signed out — and a password reset, which reuses this machinery
through `VerificationPurpose`, has no session at all.

Six digits is only a million possibilities, so the rules around it are what make it safe:

- **Hashed with BCrypt**, not the SHA-256 used for refresh tokens. Those are 32 random bytes with
  nothing to brute-force; a fast digest of six digits is reversible from a leaked dump instantly.
- **Fifteen minutes**, so an old message in an inbox is not a way in.
- **Five guesses**, counted before the comparison so a wrong guess always costs one. Passing the
  cap retires the code rather than just refusing that attempt.
- **One use**, and issuing a new code retires the previous one, so an older mail stops working.

A wrong code, an unknown address and an expired code all answer `InvalidCredentials`, and resend
answers 204 whether or not the address is registered — otherwise either endpoint would be a way to
discover who has an account.

### The gate

Sign-up issues a session before the address is proven, so the app can hold one while the reader
reads their mail. That session is not a way past verifying: `EmailVerifiedFilter` refuses every
authenticated request from an unverified account with `EmailNotVerified` (403).

Some paths stay open to it — `/auth/verify`, `/auth/verify/resend`, `/auth/refresh`, `/auth/logout`,
`/auth/me`, deleting the account, and changing its email — because locking those would leave the
reader stuck behind the gate with no way through it. An address mistyped at sign-up can never be
verified; moving the account to the right one proves that mailbox instead.

The check is a lookup per gated request rather than a claim in the access token. A claim costs
nothing per request but goes stale for the token's lifetime, so somebody who had just verified
would keep being refused for up to fifteen minutes.

`UserResponse.emailVerified` carries the state to the client, which uses it to decide where a
restored session opens: an account that never spent its code lands back on the code screen rather
than on Home.

### Sending

Mail goes through [Resend](https://resend.com) over HTTPS rather than SMTP: hosts commonly block
outbound port 25, and a provider handles the reputation work that decides whether a code reaches
an inbox at all. The sender must sit under the verified domain or the message fails SPF and DKIM.

Without `DZ_RESEND_API_KEY` the app selects `LoggingMailer`, which writes the message to the server
log instead of sending it — so the whole flow works locally with no account and no network, and the
code is readable in the output.

Sending is best-effort: a provider outage logs an error but does not roll back the sign-up that
triggered it, because the code row is committed either way and the reader can tap Resend.

## User-scoped data

Every user-scoped route is `/me`, never `/users/{id}`. The caller's identity comes from the token,
so there is no path parameter to tamper with — a `{id}` route would need a check comparing path to
token on every single call, and the one place it was forgotten would expose everybody's data. New
modules should follow the same rule.

`PUT /users/me` replaces the editable profile, so a field omitted from the body is cleared (the
photo and banner are separate, below). Email
and password are not part of it: changing an address needs a verification flow (below) and
changing a password needs the old one, so a password change gets its own endpoint later. Unknown fields in the body are
ignored rather than applied — there is a test asserting that `email`, `passwordHash` and `enabled`
cannot be smuggled in this way.

### Other readers' profiles and visibility

`GET /users/{id}` is the one place `profile_visibility` is enforced. An **Open** profile, a
friend's profile and your own come back in full: name, username, photo, banner, bio, speciality,
book and friend counts, the current book, and up to 20 shelf books. A **Private** profile seen by
anyone who is not an accepted friend comes back `restricted: true` with only name, username and
photo, so the person can still be recognised and sent a request. A pending request, either way
round, is not enough. `relationship` says how the caller stands (`Self`, `Friend`, `RequestSent`,
`RequestReceived`, `None`).

Email, phone, address, date of birth and gender are never sent to another reader. A missing,
malformed or disabled id answers 404 `ProfileNotFound`, all alike.

Everywhere else already keeps more than a name and photo to friends: `/friends` and
`/friends/{id}` (with the current book) answer only for accepted friends, while suggestions and
friend requests show a name and photo to anyone.

### Changing the email

Two steps. `POST /users/me/email/change` with `{newEmail, currentPassword}` mails a six-digit code
to the **new** address and changes nothing else; `POST /users/me/email/change/confirm` with
`{code}` spends it, moves the account there, marks it verified, and answers with the profile. The
old address then gets a notice naming the new one, so a change the owner did not make is noticed.

- `currentPassword` is required when the account has a password, so an open session alone cannot
  move the account. An account made through Google has none and is not asked; it still signs in
  through its linked Google identity whatever its email says.
- The code is the same kind as the confirmation and reset codes (V12 keeps the new address with
  it): 15 minutes, five guesses, one use, one live at a time, 60 s between sends. Asking again,
  for the same or a different address, retires the earlier code.
- Refusals use profile codes rather than auth ones: `SameEmail` 400, `EmailTaken` 409,
  `WrongPassword` 403, `WrongCode` 400, `TooManyAttempts` 429. Never 401 — the app answers a 401 by
  refreshing its session and resending, which would spend another guess.
- Sessions are kept; tokens name the account by id. Any password reset code still waiting in the
  old mailbox is retired.

### Profile photo and banner

The photo and banner are not part of `PUT /users/me`: their addresses are set only by the server,
through `PUT` and `DELETE /users/me/avatar` and `/users/me/banner`. Sending `avatarUrl` or
`bannerUrl` to `PUT /users/me` does nothing, and leaving them out never clears them.

An upload is a JPEG or PNG of up to 5 MB in a multipart part called `image`. The app crops it to
shape first; the server still checks everything and keeps its own copy:

- what the file is comes from its first bytes, not its name or declared type (`ImageUnreadable`);
- its dimensions are read from the header before decoding, and over 4000 pixels a side or 8
  million in all is refused (`ImageTooLarge`, 413), so a small file claiming to be huge cannot
  fill the memory;
- a photo must be square and a banner 3:1, within 2% (`ImageWrongShape`), and at least 256 or 750
  pixels wide (`ImageTooSmall`);
- it is trimmed to the exact shape, resized to 512 × 512 or 1500 × 500, and written out as a new
  JPEG. Nothing of the original survives but its pixels, including the location a phone camera
  hides in it.

Each upload is stored under a new random name, so no cache ever shows an old picture, and the file
it replaces is deleted once the new address is saved. Deleting the account deletes both files.

Storage is chosen by `DZ_STORAGE_TYPE`. `local` keeps files in a folder this server serves at
`/files/`, which suits development. Render wipes its disk on every deploy, so `prod` defaults to
`none`, which answers uploads with `PhotosUnavailable` (503) until real storage is configured.

`s3` keeps them in an S3-compatible bucket; production uses Cloudflare R2. The app loads pictures
straight from the bucket's public address (`DZ_STORAGE_PUBLIC_URL`, its `r2.dev` URL or a custom
domain), never through this server. To switch it on:

1. Create the bucket in R2 and allow public access (or connect a custom domain).
2. Create an R2 API token with **Object Read & Write** on that bucket only.
3. In Render, set `DZ_STORAGE_PUBLIC_URL` (https), `DZ_S3_ENDPOINT`
   (`https://<account id>.r2.cloudflarestorage.com`), `DZ_S3_BUCKET`, `DZ_S3_ACCESS_KEY_ID` and
   `DZ_S3_SECRET_ACCESS_KEY`, then `DZ_STORAGE_TYPE=s3` last.

With the type set and any setting missing, or a public address that is not https, startup fails
naming what is wrong, and Render keeps the previous deploy serving. A bucket that cannot be reached
during an upload answers `PhotosUnavailable` (503), the same as storage being off, so the app's
"try again later" covers both.

The counts on the profile (`booksRead`, `friendsCount`, `collectionsCount`) report `0` for now.
They belong to the library, friends and collections modules and will be derived from those tables
rather than stored on the user, so they cannot drift.

## There is no book catalogue

The server stores **each user's library**, not a catalogue of books.

Book metadata comes from **Gutendex and OpenLibrary** at runtime — the app's `RemoteBookRepository`
already fetches it, and `bookId` here is the id from that source. A catalogue table would be a
second copy of data we do not own, and would need syncing to stay correct.

So `library_books` holds a denormalised snapshot (title, author, cover, text URL) alongside the
user's own state (favourite, progress). Two users with the same book have two independent rows.
This mirrors the app's local `library_book` table, minus `is_downloaded` and `download_path`: those
describe one device's filesystem and stay local.

## Collections use ids the app chose

`PUT /collections/{collectionId}` takes an id the client generated, rather than a `POST` that
returns a server-assigned one. A local-first app has to be able to create a collection offline, so
it cannot wait for a round-trip — and because local and remote ids are identical, sync never has to
translate between them. Ids are unique per user, so two people can both own `sci-fi`.

A save replaces the collection wholesale, membership included, matching the app's local `update`,
which deletes every row and re-inserts the list it was given. Sending an empty `books` empties it.

> Worth knowing: the app derives the id from the title (`"Science Fiction"` → `science-fiction`), so
> two collections named the same collide and the second save overwrites the first. That is a client
> concern — the server behaves correctly either way — but it is worth fixing there.

## Deploying

Compute on **Render**, database on **Neon**. They are split because Render's free Postgres is
deleted after 30 days, while Neon's free tier is permanent. Neither needs a credit card.

The [Dockerfile](Dockerfile) builds the image and [render.yaml](render.yaml) describes the service,
so Render needs no settings entered by hand beyond the database details.

### One-time setup

1. **Neon** — create a project at <https://neon.com>, then take the connection details from the
   dashboard. The JDBC URL must end in `?sslmode=require`; Neon refuses plaintext connections.
2. **Render** — at <https://render.com>, create a Blueprint from this repository. It reads
   `render.yaml` and prompts for the three database variables.
3. Wait for the first build (several minutes — it compiles from source), then check
   `https://<your-service>.onrender.com/api/v1/ping`.

Flyway runs every migration against the empty Neon database on first startup, so there is no
schema step to do by hand.

### Environment

| Variable | Value |
| --- | --- |
| `SPRING_PROFILES_ACTIVE` | `prod` — set by `render.yaml` |
| `DZ_JWT_SECRET` | generated by Render; must be ≥ 32 bytes |
| `DZ_DB_URL` | `jdbc:postgresql://<neon-host>/<db>?sslmode=require` |
| `DZ_DB_USER`, `DZ_DB_PASSWORD` | from Neon |
| `PORT` | injected by the platform; do not set it |

The `prod` profile does three things that matter: it removes the development JWT secret so the app
**refuses to start** without a real one, hides the health endpoint's details (which otherwise
report disk paths and free space on a public URL), and stops logging SQL statements, which would
put user data in the platform's log viewer.

### What to expect

The free tier gives 512 MB. The container settles around **320 MB** under load, so there is
headroom, but the JVM flags in the Dockerfile are what make that true — without them the JVM sizes
its heap against the host and gets OOM-killed.

Render's free tier **spins down after 15 minutes of inactivity**, and the first request afterwards
takes 30–60 seconds while it starts again. Neon's compute also sleeps after 5 minutes and takes a
moment to wake. That is fine for development and demos; it is not suitable for real users, and the
app should show a loading state rather than appearing to hang.

### Pointing the app at it

Set `ApiConfig.baseUrl` in the DZ app to `https://<your-service>.onrender.com/api/v1`. Nothing else
changes — and because the URL is HTTPS, the cleartext exceptions on both platforms stop applying.

## Database schema

Flyway owns the schema. Hibernate runs with `ddl-auto: validate`, so it verifies that entities
match the tables but never alters them.

Migrations live in [`src/main/resources/db/migration`](src/main/resources/db/migration) and are
named `V<n>__<description>.sql`. To change the schema, add a new migration — never edit one that
has already run.

## Tests

```bash
./gradlew build
```

`DzServerApplicationTests.contextLoads` boots the full application context, so it currently needs
Postgres running. Moving it onto Testcontainers would remove that dependency.

## Roadmap

Built in milestones, each complete before the next starts:

- **M0 — skeleton** *(done)*: boots, connects to Postgres, Flyway wired, health endpoints
- **M1 — auth** *(done)*: `User`, BCrypt, JWT access tokens, rotating refresh tokens, the four
  `/api/v1/auth/*` endpoints
- **M2 — users** *(done)*: profile columns, `GET`/`PUT /api/v1/users/me`
- **M3 — library** *(done)*: each user's books with favourite and reading progress. Absorbs the
  "reading progress" milestone, because the app models progress on the library row rather than
  separately.
- **M4 — collections** *(done)*: user shelves and their membership, under client-chosen ids
- **M5+**: notes → highlights → reviews → friends → groups → notifications → search →
  recommendations

Known gaps to pick up later:

- Login does no BCrypt comparison when the address is unknown, so response timing can still hint at
  which emails exist. Hashing against a dummy value on the miss path closes it.
- No rate limiting, so `TooManyAttempts` is defined but never returned. Brute-force protection is
  worth adding before real accounts exist.
- `emailVerified` is stored but never checked; there is no verification email yet.
- Revoked and expired rows in `refresh_tokens` are never cleaned up.
- No OpenAPI/Swagger yet — worth adding for the app developer once springdoc supports Boot 4.

Endpoints are shaped to match the app's existing `AuthApi` contract so the client swaps backends
with minimal change.
