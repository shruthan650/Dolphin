# Security notes

## Initial administrator

The backend creates an administrator only when a new database is empty and both `ADMIN_EMAIL` and `ADMIN_PASSWORD`
are explicitly configured. The credentials are never supplied as repository defaults. The initial account is inserted
with a durable `system_state` marker, so deleting the administrator later does not cause it to be recreated on restart.
Existing non-empty D1 databases are marked initialized during schema setup. Provision a replacement administrator
through the authenticated admin-management workflow.

## Login throttling and account lockout

Login requests use both atomic, persistent D1 fixed-window counters (for the client network address and the email/network pair) and per-account lockout (`failed_login_attempts`, `locked_until`). Keys for rate-limit counters are HMAC-SHA-256 hashes, not plaintext IP addresses or email/IP pairs. Defaults are 120 attempts per IP and 8 attempts per email/IP pair per 15 minutes (`LOGIN_RATE_LIMIT_IP_MAX_ATTEMPTS`, `LOGIN_RATE_LIMIT_ACCOUNT_IP_MAX_ATTEMPTS`, `LOGIN_RATE_LIMIT_WINDOW`), plus per-account lockout after 5 consecutive wrong passwords for 15 minutes (`LOGIN_LOCKOUT_MAX_ATTEMPTS`, `LOGIN_LOCKOUT_DURATION`). Lockout is checked before password validation and reset on successful authentication.

## Class joining

Class join codes use 8 unambiguous characters generated with `SecureRandom` (`DOLPHIN-XXXXXXXX`, 40 bits of entropy) and are enforced unique in the database; existing 5-character codes remain valid. `POST /api/classes/join/{classCode}` is rate-limited per authenticated student (default 10 attempts per 15 minutes) and per source IP (default 120 attempts per 15 minutes) using persistent D1 fixed-window counters (`CLASS_JOIN_RATE_LIMIT_WINDOW`, `CLASS_JOIN_RATE_LIMIT_USER_MAX_ATTEMPTS`, `CLASS_JOIN_RATE_LIMIT_IP_MAX_ATTEMPTS`), returns a generic failure message for invalid codes, and enrolls students atomically.

The application uses `HttpServletRequest.getRemoteAddr()` and does not trust `X-Forwarded-For` or `Forwarded` headers
(`server.forward-headers-strategy` is left at `none`). Direct clients therefore cannot spoof their IP address to bypass
login or class-join rate limits. Behind a reverse proxy such as Render, `getRemoteAddr()` sees the proxy's internal IP
unless forwarded-header processing is explicitly enabled and restricted to verified proxy CIDRs (e.g.,
`server.forward-headers-strategy=native` with `server.tomcat.remoteip.internal-proxies` matching Render's proxy IPs).
Render's live proxy topology and exact internal proxy CIDRs are **unverified** from this repository and must be checked
in the hosting dashboard before enabling forwarded-header trust.

Login failures for unknown, inactive, wrong-password, and throttled accounts use a generic message. Public
registration still returns a conflict for a duplicate email to preserve the existing API contract; this allows
account-existence enumeration until an email-verification flow is introduced.

## Browser and API

The frontend continues storing bearer JWTs in `localStorage` for compatibility. This means successful script injection
could expose the current token; migrating to HttpOnly cookies requires a separate CSRF/session design and is not part
of this change. The Vercel configuration adds a restrictive Content Security Policy and standard browser security
headers. It permits the current API host (`https://dolphin-rlvv.onrender.com`) and local development API
(`http://localhost:8080`); update `connect-src` when the deployed API host changes. Inline style attributes remain
allowed for existing React-rendered styles, while inline scripts are blocked.

API CORS accepts only exact origins from `CORS_ALLOWED_ORIGINS`; wildcard patterns are rejected. Set production origins
in the hosting environment. No deployment configuration was changed or deployed as part of this work.

## Database and runtime scope

Login counters and bootstrap state are additive D1 tables; existing user records and other application data are not
dropped or rewritten. D1 provider errors returned by the API are sanitized and the Cloudflare token is not logged.
Database credentials must be provided through the environment or the ignored local `backend/d1.env` file.

No Cloudflare Worker source or production hosting runtime configuration is tracked in this repository. Worker-specific
endpoints, production origin values, proxy topology, and deployed headers therefore require separate verification.
