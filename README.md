# Dolphin

Dolphin is a student progress tracking system for colleges. Administrators create teacher accounts, teachers create
classes and share a class code, and students join with that code. Students then track their **projects** and
**LeetCode problem-solving**, and teachers follow the progress of every student in their classes.

> **Storage:** all users, classes, projects and LeetCode entries are stored in **Cloudflare D1** (free tier).
> The backend needs Cloudflare credentials to start — see [Cloudflare D1 storage](#cloudflare-d1-storage).

---

## Architecture

```text
React (Vite) frontend
        │  REST + JWT (Authorization: Bearer <token>)
        ▼
Spring Boot controllers      ← thin, @PreAuthorize role checks
        ▼
Services                     ← business rules + ownership checks
        ▼
Repository interfaces        ← UserRepository, ClassRepository, ProjectRepository, LeetCodeRepository
        ▼
D1*Repository                ← Cloudflare D1 implementations
        ▼
Cloudflare D1 (SQLite)       ← via the Cloudflare REST API
```

It is a single modular monolith: auth, admin, teacher, student, class, project and LeetCode modules live in one
Spring Boot application. Data is persisted in Cloudflare D1; no local database server is needed.

### Backend layout (`backend/src/main/java/com/dolphin`)

| Package | Contents |
|---|---|
| `controller` | REST endpoints (`Auth`, `Admin`, `Teacher`, `Student`, `Class`, `Project`, `LeetCode`) |
| `service` | Business logic, ownership checks, dashboard calculations, class-code generation |
| `repository` | Persistence interfaces |
| `repository/memory` | `InMemory*Repository` implementations, used only by the automated tests |
| `repository/d1` | Cloudflare D1 client and `D1*Repository` implementations; schema in `resources/d1/schema.sql` |
| `model` | `User`, `ClassEntity`, `Project`, `LeetCodeEntry`, enums |
| `dto` | Request / response records (never expose `passwordHash`) |
| `mapper` | Model ↔ DTO conversion |
| `security` | `JwtService`, `JwtAuthenticationFilter`, JSON 401/403 handlers |
| `exception` | Custom exceptions, `ErrorResponse`, `GlobalExceptionHandler` |
| `config` | `SecurityConfig` (JWT, CORS), BCrypt, development admin seeder |

### Frontend layout (`frontend/src`)

`services/` (Axios instance + one service per domain), `context/AuthContext.jsx`, `hooks/useAuth.js`,
`routes/ProtectedRoute.jsx` + `RoleRoute.jsx`, reusable `components/` (buttons, inputs, modals, tables, cards,
empty/loading/error states, toasts) and role-specific `pages/`.

Light and dark themes come from CSS variables in `styles/index.css` (`:root` and `:root[data-theme='dark']`).
`context/ThemeContext.jsx` follows the system preference until the user picks a theme with the header toggle; the
choice is kept in `localStorage` (`dolphin.theme`) and applied before first paint by a small script in `index.html`.

---

## Roles

| Role | Can | Cannot |
|---|---|---|
| **ADMIN** | Sign in, view system dashboard, create teachers, list teachers / students / users, activate, deactivate or delete teachers, delete students, edit own profile | Create classes, join classes, create projects or LeetCode entries, delete own account |
| **TEACHER** | Create / edit / delete **own** classes, see class codes, view students enrolled in **own** classes and their projects & LeetCode progress **of those classes**, remove a student from an own class (deleting that class's data of the student), give advice on their students' work, edit own profile, delete own account | Create teachers or admins, access admin APIs, touch another teacher's classes, see students outside own classes, delete accounts of others |
| **STUDENT** | Self-register (always as STUDENT), join and leave classes, create / update / delete **own** projects and LeetCode entries (each belongs to one joined class), edit own profile, delete own account | Choose a role, create teachers or classes, access admin or teacher APIs, view or modify another user's data |

### Data ownership

| Data | Scope | Removed when |
|---|---|---|
| Name, email, password, GitHub / LeetCode profile | Global (account) | The account is deleted |
| Class membership | Class | The student leaves / is removed, the class or the account is deleted |
| Projects, LeetCode entries | Class (`class_id`) | The student leaves / is removed from **that** class, or the account is deleted |
| Advice | The project / entry it is about | Its target, the student or the authoring teacher is deleted |

Leaving or being removed from a class deletes only the student's data **of that class**, in one atomic D1 batch;
other classes and the account are untouched. Deleting a class (or its teacher) unenrols its students and keeps their
work as *unassigned* (`class_id = NULL`). Projects and entries created before classes were tracked were assigned to
the student's class when the student was in exactly one; otherwise they are unassigned. Unassigned work is visible to
all of the student's teachers and is never deleted by leaving a class.

Security is enforced on the backend:

* **Role checks** — URL rules in `SecurityConfig` plus `@PreAuthorize` on every controller.
* **Ownership checks** — in services (`project.ownerId == authenticated user`, `class.teacherId == authenticated
  teacher`, teacher may only read students enrolled in one of their classes). Violations return **403**.
* Owner IDs (`ownerId`, `studentId`, `teacherId`) are **never** accepted from the client; they come from the JWT.
* Passwords are hashed with **BCrypt**; deactivated accounts are rejected on every request.
* **Login lockout & throttling** — 5 consecutive wrong passwords lock the account for 15 minutes (configurable
  via `LOGIN_LOCKOUT_MAX_ATTEMPTS` and `LOGIN_LOCKOUT_DURATION`; rejected with HTTP 401 `Invalid email or password`,
  even with the right password), complementing persistent IP and email/IP fixed-window rate limits (HTTP 429).
  Counters and locks are stored in D1 and updated atomically, so restarts, multiple instances, or parallel requests
  cannot bypass them. Login failures never reveal whether an email exists or is locked.
* **Class-join protection** — generated class codes use 8 unambiguous `SecureRandom` characters (`DOLPHIN-XXXXXXXX`),
  join attempts are rate-limited per student and IP in D1 (HTTP 429), and invalid codes return a generic 404.
* Changing the password or email revokes every older token (a `ver` claim checked against `users.token_version`);
  the response carries a new token for the current session.

Frontend route guards only improve UX; they are not the security boundary.

---

## Setup

### Prerequisites

* **Java 17+** (tested with Temurin 21)
* **Node.js 18+** and npm
* Maven is **not** required — the project ships a Maven wrapper (`mvnw` / `mvnw.cmd`) that downloads it.

### 1. Backend

First complete the one-time [Cloudflare D1 setup](#cloudflare-d1-storage), which creates `backend/d1.env` with
the Cloudflare credentials and `JWT_SECRET` (at least 32 characters). The backend reads that file automatically and
refuses to start without it.

```powershell
cd backend
.\mvnw.cmd spring-boot:run      # macOS / Linux: ./mvnw spring-boot:run
```

The API runs at `http://localhost:8080/api`.

Optional environment variables:

| Variable | Default | Purpose |
|---|---|---|
| `JWT_SECRET` | — (required) | HMAC key for signing tokens |
| `JWT_EXPIRATION` | `86400000` | Token lifetime in ms (24 h) |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:5173` | Comma-separated exact allowed frontend origins (no wildcards) |
| `LOGIN_LOCKOUT_MAX_ATTEMPTS` | `5` | Consecutive wrong passwords before account lockout |
| `LOGIN_LOCKOUT_DURATION` | `15m` | Account lockout duration |
| `CLASS_JOIN_RATE_LIMIT_USER_MAX_ATTEMPTS` | `10` | Max class-join attempts per student per window |
| `ADMIN_EMAIL` | `admin@dolphin.com` | Development admin email |
| `ADMIN_PASSWORD` | `Admin@12345` | Development admin password |

Run the tests:

```bash
cd backend
./mvnw test        # Windows: .\mvnw.cmd test
```

### Logging and request tracing

The backend writes structured logs to `backend/logs/dolphin.log` and rotates them daily into `backend/logs/archive`.
Each log line includes a request ID and logger context so you can trace a single user/session request across the app.
The app also creates the log directory automatically before Logback starts, which prevents startup failures on clean environments or Render-like containers where the `./logs` folder does not exist yet.

Optional environment variables:

| Variable | Default | Purpose |
|---|---|---|
| `LOG_PATH` | `./logs` | Base directory for application logs |
| `LOG_LEVEL` | `INFO` | Global application log level |

Example local paths:

```text
backend/logs/dolphin.log
backend/logs/archive/dolphin.2026-10-10.log.gz
```

> Render’s filesystem is ephemeral, so logs are best treated as runtime diagnostics rather than long-term storage. For persistent log retention, attach a volume or ship logs to an external collector.

### 2. Frontend

```bash
cd frontend
cp .env.example .env     # Windows: copy .env.example .env
npm install
npm run dev
```

Open `http://localhost:5173`. `VITE_API_URL` in `.env` points at the backend
(default `http://localhost:8080/api`). Production build: `npm run build`.

---

## Deployment (Render + Vercel)

The backend runs on **Render** (Docker, free plan) and the frontend on **Vercel**; data stays in Cloudflare D1.
Both platforms deploy from a GitHub repository. `backend/d1.env` and `.env` files are git-ignored and must never be
committed — on Render the same values are entered as environment variables.

### 1. Backend on Render

1. [dashboard.render.com](https://dashboard.render.com) → **New → Blueprint** → connect the GitHub repository.
   Render reads `render.yaml` and creates the `dolphin-backend` web service from `backend/Dockerfile`.
2. When asked, fill in `CLOUDFLARE_ACCOUNT_ID`, `CLOUDFLARE_D1_DATABASE_ID`, `CLOUDFLARE_API_TOKEN` and
   `ADMIN_PASSWORD` (same values as in `backend/d1.env`), and for now `CORS_ALLOWED_ORIGINS=http://localhost:5173`.
   `JWT_SECRET` is generated by Render.
3. Wait for the deploy, then open `https://<service>.onrender.com/api/health` → `{"status":"UP"}`.

### 2. Frontend on Vercel

1. [vercel.com/new](https://vercel.com/new) → import the same repository.
2. **Root Directory:** `frontend` (framework Vite is detected; `frontend/vercel.json` adds the SPA rewrite).
3. **Environment Variable:** `VITE_API_URL=https://<service>.onrender.com/api`, then **Deploy**.

### 3. Connect them

On Render, set `CORS_ALLOWED_ORIGINS` to your exact Vercel URL(s), e.g.
`https://dolphin.vercel.app` (comma-separated if multiple; wildcard patterns are rejected), and save —
Render redeploys automatically.

### Notes

* **Free Render services sleep after 15 minutes without traffic**; the first request afterwards takes about a minute
  while the backend starts.
* `ADMIN_EMAIL` / `ADMIN_PASSWORD` are only used to create the admin when the database has no admin yet; afterwards
  the admin changes their email and password from the Profile page.
* Changing `VITE_API_URL` on Vercel requires a redeploy (it is baked in at build time).

## Development admin

On startup the backend creates the admin account from these variables when no admin exists yet (the first start
against an empty database). They are not re-applied later, so a password or email changed on the Profile page sticks:

| Email | Password |
|---|---|
| `ADMIN_EMAIL` (default `admin@dolphin.com`) | `ADMIN_PASSWORD` (default `Admin@12345`, **development only**) |

Always set a strong `ADMIN_PASSWORD` (in `backend/d1.env` and on Render) for any shared database.
No teachers, classes, projects or students are seeded.

### Try the full flow

1. Sign in as the admin → **Teachers → Create teacher**.
2. Log out, sign in as the teacher → **My Classes → Create class** → copy the class code.
3. Log out → **Student sign up** on the login page (students self-register) → enter the class code to join.
4. As the student: **Projects → Create project**, **LeetCode → Add problem**.
5. Log out, sign in as the teacher → open the class → click the student to see their projects and LeetCode progress.

---

## API reference

All endpoints are under `/api`. Protected endpoints require `Authorization: Bearer <token>`.

### Auth

| Method | Path | Access | Description |
|---|---|---|---|
| POST | `/auth/login` | Public | `{email, password}` → `{token, userId, name, email, role, githubUrl, leetCodeUrl, expiresIn}` |
| POST | `/auth/register` | Public | Student self-registration `{name, email, password, confirmPassword, githubUrl, leetCodeUrl}` → same as login (201). Both profile URLs are required (`https://github.com/<user>`, `https://leetcode.com/u/<user>`) |
| GET | `/auth/me` | Any signed-in user | Current user profile |

Login answers 401 `Invalid email or password` for an unknown email, wrong password, or locked account, and 429
`Invalid email or password` when IP or account/IP rate limits are exceeded.

### Own account (any role)

| Method | Path | Description |
|---|---|---|
| GET | `/users/me` | Own profile (never contains the password hash) |
| PUT | `/users/me` | `{name, githubUrl, leetCodeUrl}`; the links are required for students, optional otherwise |
| PUT | `/users/me/email` | `{newEmail, currentPassword}` → new session `{token, …}` (409 duplicate, 400 wrong password) |
| PATCH | `/users/me/password` | `{currentPassword, newPassword, confirmPassword}` → new session; other sessions are signed out |
| DELETE | `/users/me` | `{currentPassword, confirmation: "DELETE"}` deletes own account (204; 403 for admins) |

### Admin (`ADMIN`)

| Method | Path | Description |
|---|---|---|
| GET | `/admin/dashboard` | Totals for users, teachers, students, classes, projects, LeetCode entries + recent users |
| POST | `/admin/teachers` | Create teacher `{name, email, password, confirmPassword}` (201, 409 on duplicate email) |
| GET | `/admin/teachers` | List teachers |
| PATCH | `/admin/teachers/{id}/status` | `{active: true/false}` activate / deactivate |
| DELETE | `/admin/teachers/{id}` | Delete a teacher and their classes; enrolled students keep their accounts and work (204) |
| DELETE | `/admin/students/{id}` | Delete a student with their projects, LeetCode entries, advice and enrolments (204) |
| GET | `/admin/students` | List students |
| GET | `/admin/users` | List all users |

### Classes

| Method | Path | Access | Description |
|---|---|---|---|
| POST | `/classes` | TEACHER | Create `{className, semester, branch, section}` (201, code generated) |
| GET | `/classes/mine` | TEACHER | Own classes |
| GET | `/classes/{id}` | TEACHER (owner) | Class + enrolled students with progress summary |
| PUT | `/classes/{id}` | TEACHER (owner) | Update class |
| DELETE | `/classes/{id}` | TEACHER (owner) | Delete class; students' work of it becomes unassigned (204) |
| DELETE | `/classes/{id}/students/{studentId}` | TEACHER (owner) | Remove student and their data of this class (204) |
| POST | `/classes/join/{classCode}` | STUDENT | Join (404 generic invalid code, 409 already joined, 429 rate-limited) |

### Teacher (`TEACHER`)

| Method | Path | Description |
|---|---|---|
| GET | `/teacher/dashboard` | Classes, students, projects, LeetCode entries, problems solved, recent activity |
| GET | `/teacher/students` | Students in own classes |
| GET | `/teacher/students/{studentId}` | Student profile, stats, projects, LeetCode (403 if not in own class) |
| GET | `/teacher/students/{studentId}/projects` | Student's projects of own classes (and unassigned ones) |
| GET | `/teacher/students/{studentId}/leetcode` | Student's LeetCode entries of own classes (and unassigned ones) |
| GET | `/teacher/projects` | Projects of own classes, with `ownerName` and `className` |
| GET | `/teacher/leetcode` | LeetCode entries of own classes, with `studentName` and `className` |

### Student (`STUDENT`)

| Method | Path | Description |
|---|---|---|
| GET | `/student/dashboard` | Joined classes, project count, LeetCode stats, recent projects & problems |
| GET | `/student/classes` | Joined classes |
| DELETE | `/student/classes/{classId}` | Leave a class; own projects, LeetCode entries and advice of that class are deleted (204; 404 if not enrolled) |
| PUT | `/student/profile-links` | Add/update `{githubUrl, leetCodeUrl}` → updated user profile |
| POST | `/projects` | Create `{classId, title, description, githubUrl, liveUrl, technologies[]}` (201; 403 if not enrolled in the class) |
| GET | `/projects/my` | Own projects |
| GET | `/projects/{id}` | Own project |
| PUT | `/projects/{id}` | Update own project; optional `classId` moves it to another joined class (403 if not owner) |
| DELETE | `/projects/{id}` | Delete own project (204) |
| POST | `/leetcode` | Create `{classId, problemName, problemUrl, difficulty, status, topic, solvedAt}` (201; 403 if not enrolled in the class) |
| GET | `/leetcode/my` | Own entries |
| PUT | `/leetcode/{id}` | Update own entry; optional `classId` as for projects (403 if not owner) |
| DELETE | `/leetcode/{id}` | Delete own entry (204) |

`difficulty`: `EASY | MEDIUM | HARD` · `status`: `SOLVED | ATTEMPTED | IN_PROGRESS`.
A `SOLVED` entry without `solvedAt` defaults to today.

### Advice

| Method | Path | Access | Description |
|---|---|---|---|
| POST | `/advice` | TEACHER | `{targetType: PROJECT or LEETCODE, targetId, message}`: advice on a project / LeetCode entry of a student in an own class (201, 403 otherwise) |
| DELETE | `/advice/{id}` | TEACHER (author) | Delete own advice (204) |
| GET | `/advice/my` | STUDENT | All advice given to me, newest first, with teacher name and project/problem title |

Teachers also get the student's advice in `GET /teacher/students/{studentId}` (`advice` field). Deleting a project,
LeetCode entry, student or teacher removes the related advice.

### Errors

Every error uses the same shape (`errors` only appears for validation failures):

```json
{
  "status": 403,
  "message": "You are not allowed to modify this project",
  "timestamp": "2026-10-06T10:00:00",
  "path": "/api/projects/123",
  "errors": { "title": "Title is required" }
}
```

Status codes used: `200, 201, 204, 400, 401, 403, 404, 409, 500`.

---

## Cloudflare D1 storage

All users, classes, projects and LeetCode entries are stored in a
[Cloudflare D1](https://developers.cloudflare.com/d1/) database (serverless SQLite). The backend keeps running
wherever you run it today and talks to D1 over Cloudflare's REST API; nothing has to be deployed to Cloudflare.

### One-time setup (Cloudflare dashboard)

1. Sign up / log in at [dash.cloudflare.com](https://dash.cloudflare.com) (the free plan is enough).
2. **Storage & Databases → D1 SQL Database → Create**, name it `dolphin`. Copy its **Database ID**.
3. Copy your **Account ID** (shown on the account home page, or in the dashboard URL after `dash.cloudflare.com/`).
4. **My Profile → API Tokens → Create Token → Create Custom Token**: permission **Account · D1 · Edit**, limited
   to your account. Copy the token — it is shown only once.

You do not need to create tables: on startup the backend applies `backend/src/main/resources/d1/schema.sql`
(idempotent `CREATE TABLE IF NOT EXISTS …`) and seeds the admin account if it does not exist yet.

### Configure the backend

Create `backend/d1.env` (ignored by git — never commit it):

```properties
CLOUDFLARE_ACCOUNT_ID=<account id>
CLOUDFLARE_D1_DATABASE_ID=<database id>
CLOUDFLARE_API_TOKEN=<api token>
JWT_SECRET=<long random string, at least 32 characters>
```

Then start the backend normally (`.\mvnw.cmd spring-boot:run`). Environment variables with the same names
override the file. Look for `Cloudflare D1 schema is up to date` in the log.

| Variable | Default | Purpose |
|---|---|---|
| `CLOUDFLARE_ACCOUNT_ID` | — | Required |
| `CLOUDFLARE_D1_DATABASE_ID` | — | Required |
| `CLOUDFLARE_API_TOKEN` | — | Required; needs **D1 Edit** |
| `CLOUDFLARE_D1_TIMEOUT` | `15s` | Per-request timeout |

### Free-tier limits and trade-offs

* D1 free tier: **5 million rows read / day, 100,000 rows written / day, 5 GB storage** (resets 00:00 UTC). When a
  limit is hit, requests fail with a 500 until the reset.
* Every database call is an HTTPS round-trip to Cloudflare, so pages are slower than with a local database, and
  the Cloudflare API's general rate limit (about 1,200 requests per 5 minutes per account) applies. Each API
  request to Dolphin makes several D1 calls (authentication alone loads the user), so this suits a class-sized
  deployment, not heavy traffic. For more, run the queries from a Cloudflare Worker with a D1 binding instead —
  only `CloudflareD1Client` would change.
* Multi-statement writes (saving a class with its students, deleting a class) are sent as one D1 batch, which
  runs as a single transaction.

### Tests

`mvnw test` runs the whole suite twice: once on in-memory storage and once on the D1 repositories, using a local
SQLite engine in place of Cloudflare (D1 is SQLite). `CloudflareD1ClientTest` checks the REST request/response
format against a mock server. No Cloudflare account is needed to run the tests.
