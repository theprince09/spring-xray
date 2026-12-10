# Spring X-Ray (working name)

Paste a public Spring Boot repo from GitHub. While it is read you see real progress from the server (each file as it
is parsed), then the map opens.

The interface is deliberately plain: neutral greys, one accent for selection and the traced path, colour only where it
means something (severity, who can call an endpoint), IBM Plex Sans and Plex Mono, light and dark following the
system with a toggle. The architecture map is the main view.

What you get:

- **Overview** (the first tab): what the project is and where to start. The name, Spring Boot and Java versions and
  the libraries in the build; the main class and anything that runs on its own (startup runners, `@Scheduled` jobs,
  message listeners); how callers sign in and which roles are checked; which database each profile uses (without
  user names or passwords) and what manages the tables; the main packages; the endpoints worth tracing first; and a
  short reading order from the main class down to the table.
- **Architecture**: every controller, service, repository and entity laid out in its layer, with who injects whom.
  Click a class to trace its dependencies both ways. On big repos, crowded layers open grouped by package (click a
  package to open it), any layer can be collapsed, and ⌘K or `/` finds a class or a package and zooms to it.
  A 1,000-class repo opens in about half a second and pans smoothly ([docs/performance.md](docs/performance.md)).
- **Endpoints**: every REST route with its method, full path, parameters (path, query, body, header) and handler.
- **Database model**: an ER diagram of the JPA entities: tables, columns, required fields and relations.
- **Request flow trace**: pick an endpoint and see the exact path it takes, method by method:
  `OrderController.checkout()` → `OrderService.placeOrder()` → `OrderRepository.save()` → `orders` table,
  animated on the graph. Interfaces resolve to their implementations.
- **Blast radius**: pick a class and see everything that could break if it changes, including the endpoints.
- **Focus and search**: ⌘K / Ctrl+K jumps to any class or endpoint; Focus shows a class with only its direct connections.
- **Code health**: Spring-specific findings such as circular dependencies, `@Transactional` methods that never run,
  field injection, entities exposed in the API, missing `@Valid` and eager collections. Each finding shows the code,
  how to fix it, and (optionally) an AI explanation written for that exact code.
- **Security & Config X-Ray**: reads the `SecurityFilterChain` and `@PreAuthorize`/`@Secured` annotations (or Apache
  Shiro's filter map and `@RequiresPermissions`) and shows who can call every endpoint (public, login, a role). In a repo
  with several apps, each app's rules apply only to its own endpoints. It also flags risky settings in `application.yml`/`.properties`
  and committed `.env` files: `ddl-auto=create`, actuator `*`, the H2 console, stack traces in errors, open CORS,
  disabled CSRF, plain-text password encoders and hardcoded secrets. Secret values are always masked.
- **Health score A–F**: one grade with every lost point listed, plus a README badge.
- **Export**: a Markdown report (GitHub renders its Mermaid diagram), the architecture as Mermaid or a full PNG,
  a traced request as a Mermaid sequence diagram, and a print-ready page you can save as PDF.

**Plain Java too**: when a repo has no Spring annotations at all (a course project, a CLI app), it switches to a
plain Java view: layers are guessed from package and class names (`api/`, `menu/` → UI and API, `service/` → Services,
`model/` → Model, a class with `main()` → Entry point), drawn as dashed boxes, and the lines show which classes use which.

The analysis is static: the Java source is parsed with JavaParser into syntax trees and read with fixed rules.
Nothing is compiled or run, and the same commit always gives the same result. The AI only writes explanations.

> 30-Week Challenge · Week 7 · by [Prince Raj](https://www.linkedin.com/in/itsmeprince09)

## How it works

```
GitHub URL
  → resolve default branch and latest commit SHA (GitHub API)
  → cache hit? return it (memory, then Postgres), keyed by commit SHA
  → download the zip into memory (size-capped, never written to disk)
  → parse every .java file on Java 21 virtual threads (JavaParser)
  → classify (Controller / Service / Repository / Entity …), resolve types like javac would
  → build the dependency graph, endpoints, entity model, and run the smell rules
  → cache and return JSON → React + React Flow draw it
```

| Layer | Tech |
|---|---|
| Backend | Java 21, Spring Boot 3.4, JavaParser, Caffeine, JDBC + Postgres (optional) |
| Frontend | React 18, Vite, React Flow, dagre |
| AI | Gemini API (`gemini-3.5-flash-lite` by default), optional |
| Hosting | Render (Docker, backend), Netlify (frontend), Neon (Postgres) |

## Run it locally

You need Java 21, Maven and Node 20+. Use two terminals.

```bash
# 1. backend on :8080
cd backend
mvn spring-boot:run

# 2. frontend on :5173
cd frontend
npm install        # first time only
npm run dev
```

Open http://localhost:5173. The "sample shop app" link works even without the backend.

Optional, in the backend terminal before starting it:

```bash
export GITHUB_TOKEN=github_pat_...   # 5,000 GitHub API calls/hour instead of 60
export GEMINI_API_KEY=...            # turns on "Explain this code with AI"
export DATABASE_URL=postgres://...   # cache that survives restarts
```

Tests: `mvn verify` in `backend/` (137 tests) and `npm test` in `frontend/`. Tested on 20 real repos, from a 4-file guide to 1,100+ files:
see [docs/real-repo-tests.md](docs/real-repo-tests.md) and run `python3 scripts/check_real_repos.py` against a running backend.

## Deploy

The short version, with the steps that need your accounts: [docs/deploy-checklist.md](docs/deploy-checklist.md).

### 1. Backend on Render

1. Push this repo to GitHub.
2. In Render: **New → Blueprint**, pick the repo. It reads `render.yaml` and creates `spring-xray-api`
   (Docker, free plan, Singapore, health check on `/actuator/health`).
3. Fill in the variables it asks for:

| Variable | Required | What it's for |
|---|---|---|
| `ALLOWED_ORIGINS` | yes | Your Netlify URL, e.g. `https://spring-xray.netlify.app` (comma-separate several) |
| `GITHUB_TOKEN` | strongly recommended | A fine-grained token with **no permissions** (public repos only). Without it GitHub allows 60 calls/hour for the whole server. |
| `GEMINI_API_KEY` | no | From Google AI Studio. Without it the AI button is hidden. |
| `DATABASE_URL` | no | Neon connection string. Without it the cache lives in memory and resets when Render sleeps. |
| `GEMINI_MODEL` | no | Defaults to `gemini-3.5-flash-lite`. |
| `RATE_ANALYSES`, `RATE_EXPLAINS`, `MAX_CONCURRENT` | no | Per-IP limits per 15 minutes (10 and 20), and analyses running at once (2). |

### 2. Database on Neon (optional)

Create a free project, copy the connection string (`postgresql://…?sslmode=require`) into `DATABASE_URL`.
The app creates its one table (`analysis_cache`) on first use and deletes rows older than 30 days.
If the database is down, the app keeps working from memory.

### 3. Frontend on Netlify

1. **Add new site → Import from Git**, pick the repo, set **Base directory** to `frontend`.
   Build settings come from `frontend/netlify.toml`.
2. Under **Environment variables** add `VITE_API_URL` = your Render URL (e.g. `https://spring-xray-api.onrender.com`).
3. Deploy, then put the Netlify URL into Render's `ALLOWED_ORIGINS`.

`netlify.toml` also sets security headers and a Content-Security-Policy that allows API calls to `*.onrender.com`.
If the API moves to another domain, add it to `connect-src`.

### CI

`.github/workflows/ci.yml` runs the backend tests and the frontend build on every push and pull request.

## API

| Method | Path | What it does |
|---|---|---|
| `POST` | `/api/analyze` | Body `{"repoUrl": "github.com/owner/repo"}`. Also accepts `owner/repo` and `/tree/branch` links. |
| `POST` | `/api/analyze/stream` | Same body, answered as Server-Sent Events: `stage`, `files` (batched, with a first guess at each class's layer), then `result` or `error` (a ProblemDetail). |
| `POST` | `/api/explain` | Body: a finding's `rule`, `title`, `detail`, `className`, `snippet`. Returns `{text, cached}`. |
| `GET` | `/api/recent` | Recently analyzed repos for the landing page. |
| `GET` | `/api/badge/{owner}/{repo}.svg` | README badge with the latest health grade. Never starts an analysis. |
| `GET` | `/api/features` | `{"aiExplain": true/false}` |
| `GET` | `/actuator/health` | Health check for Render. |

Errors are [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) ProblemDetail JSON with a readable `detail`:
400 bad input, 404 repo or branch not found, 413 repo too large, 429 rate limited (with `Retry-After`),
502 GitHub unavailable, 503 server busy or AI unavailable.

## Limits and safety

- Public repos only. Code is read in memory and never executed or written to disk.
- Caps: 50 MB zip, 3,000 `.java` files, 500 KB per file, 100,000 zip entries (zip-bomb safe).
- Per IP: 10 fresh analyses and 20 AI explanations per 15 minutes. Cached repos don't count.
- At most 2 analyses run at once; others wait up to 20 s, then get a 503 with `Retry-After`.
- The AI endpoint only takes a known rule plus a size-capped snippet, so it can't be used as a general chatbot.
  Repo code is passed to the model as untrusted data.
- Secrets live only in environment variables. `.env*` files are git-ignored except the `.example` ones.

## Code health rules

| Rule | Severity | Why it matters |
|---|---|---|
| Circular dependency | High | Spring Boot 2.6+ refuses to start with circular references by default |
| `@Transactional` that never runs | High | Private, final or static methods aren't proxied: no transaction, no rollback |
| Field injection | Medium | Hidden dependencies, half-built objects, harder tests |
| Entity used as API model | Medium | Leaks the schema, lazy-loading errors, mass assignment |
| Eagerly loaded collection | Medium | Loads whole collections on every query (N+1 trap) |
| Too many dependencies | Medium | 8+ collaborators usually means several jobs in one class |
| Request body isn't validated | Low | `@RequestBody` without `@Valid` skips its constraints |
| Controller talks to the database | Low | Fine for CRUD; logic drifts into controllers as it grows |
| Very large class | Low | 600+ lines |

## Security and config rules

| Rule | Severity | Why it matters |
|---|---|---|
| Hardcoded secret (config, `.env`, Java constants, `@Value` defaults, known key formats) | High (Medium for a fallback default, Low in dev profiles) | Anyone who reads the repo can use it, and it stays in git history |
| Every unlisted request is public (`anyRequest().permitAll()`) | High (Medium with method security) | New endpoints start out public |
| Passwords stored as plain text or with a fast hash | High | One leak exposes every password |
| Actuator `*`, `env`, `heapdump`, `shutdown` exposed | High | Config values, memory and controls over HTTP |
| `ddl-auto=create` / `create-drop` | High (`update`: Medium) | Tables dropped on every start |
| Write endpoint anyone can call | Medium | Login, sign-up and auth paths are skipped |
| CORS open to every origin | Medium (High with credentials) | Any website can call the API from a visitor's browser |
| CSRF disabled | Medium (Low for token APIs) | Session-based apps become open to cross-site requests |
| H2 console on, stack traces in errors | Medium | Internals exposed |
| No Spring Security | Medium | Every endpoint is open |
| SQL logging, debug logging, frame options off | Low | Noise, data in logs, clickjacking |

Dev, local and test profiles (`application-dev.yml` and friends) are treated as low risk or skipped.

## Health score

Start at 100. Each finding costs High 8, Medium 3 or Low 1 points, and one rule can cost at most 16, so a single
pattern repeated across a big repo can't sink the grade alone. A 90+, B 80+, C 70+, D 60+, F below.

## Project status

| Day | Scope | Status |
|---|---|---|
| 1 | GitHub URL → zip download → in-memory `.java` extraction | ✅ |
| 2 | JavaParser: classes, layers, dependency graph | ✅ |
| 3 | Endpoints and entity/ER extraction | ✅ |
| 4 | React UI: strata graph, endpoints, database model | ✅ |
| 5 | Code health rules, AI explanations, cache, rate limits, deploy configs, CI | ✅ |
| 6 | Flow trace, blast radius, ⌘K search, focus, demo repos | ✅ |
| 6b | Security and config X-ray, health score and badge, export | ✅ |
| 6c | Onboarding "start here", final name, deploy | |
| 7 | Demo video, LinkedIn post | |
