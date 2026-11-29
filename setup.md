# Saathi (साथी) — Development & Production Setup Guide

This guide covers how to set up, run, and deploy the **Saathi backend**, **background workers / voice gateway**, and **Android Jetpack Compose app** in both **Development (`dev`)** and **Production (`prod`)** environments—with plain-English explanations of what each step does.

## Project Docs & Key Files

- **Product Vision:** [product-vision.md](file:///Users/anshumanpandey/antigravity-projects/Sathi/product-vision.md)
- **High-Level Design:** [product-hld.md](file:///Users/anshumanpandey/antigravity-projects/Sathi/product-hld.md)
- **Low-Level Design:** [product-lld.md](file:///Users/anshumanpandey/antigravity-projects/Sathi/product-lld.md)
- **PostgreSQL Schema:** [database-schema.sql](file:///Users/anshumanpandey/antigravity-projects/Sathi/database-schema.sql)
- **OpenAPI 3.1 Contracts:** [api-contracts.yaml](file:///Users/anshumanpandey/antigravity-projects/Sathi/api-contracts.yaml)
- **CI Workflow:** [.github/workflows/ci.yml](file:///Users/anshumanpandey/antigravity-projects/Sathi/.github/workflows/ci.yml)

---

## 1. Prerequisites

| Environment | Required Tools |
|---|---|
| **Dev — Backend (Full Stack)** | Docker (`docker`, `docker-compose`, and `colima` or Docker Desktop) |
| **Dev — Backend (Local Python / SQLite)** | Python 3.12+, `uv` |
| **Dev — Android App** | Android Studio (or JDK 17 + Gradle 8.9 + Android SDK `platforms/android-36`) |
| **Prod — Backend** | Container registry + orchestrator (ECS / Kubernetes / Cloud Run / VM), Managed PostgreSQL 16, Managed Redis 7, HTTPS/WSS Load Balancer |
| **Prod — Android App** | JDK 17, Android SDK, release signing keystore, Google Play Console |

---

## 2. Development Setup (`dev`)

### 2.1 How Docker & Colima Work on macOS (First-Time Setup)

Docker containers are **Linux** programs, and macOS cannot run Linux containers natively. On a Mac:
- **Colima** runs a lightweight, headless Linux Virtual Machine (VM) in the background that hosts the Docker engine.
- **`docker` + `docker-compose`** are the CLI tools on your Mac that talk to Colima to build images, start containers, and stream logs.

1. **Install the tools (macOS + Homebrew):**
   ```bash
   brew install docker docker-compose colima
   ```
   - `docker`: Installs the `docker` CLI client.
   - `docker-compose`: Installs the Compose plugin so `docker compose ...` can orchestrate all services together.
   - `colima`: Installs the lightweight Linux VM runtime (and its `lima` dependency).

2. **Register the `docker-compose` plugin in `~/.docker/config.json`:**
   ```json
   {
     "cliPluginsExtraDirs": [
       "/opt/homebrew/lib/docker/cli-plugins"
     ]
   }
   ```
   - **Why:** Tells the `docker` CLI where Homebrew installed the `compose` plugin.

3. **Start the Colima Linux VM:**
   ```bash
   colima start
   ```
   - **Why:** Boots the Linux VM and Docker daemon. *(Run `colima start` once after rebooting your Mac, or run `brew services start colima` to auto-start at login.)*

---

### 2.2 Backend in Dev — Option A: Docker Compose (Recommended)

[docker-compose.yml](file:///Users/anshumanpandey/antigravity-projects/Sathi/backend/docker-compose.yml) builds one shared Python image from [Dockerfile](file:///Users/anshumanpandey/antigravity-projects/Sathi/backend/Dockerfile) and runs **6 containers** on a private virtual network:

```text
Your Mac / Android Emulator
   │  (port 8000)         │  (port 8001)
   ▼                      ▼
[api-server]        [voice-gateway]
   │                      │
   ▼                      │
[postgres:5432] ◄── [outbox-scheduler] ──► [redis:6379] ──► [job-worker]
```

1. **Enter the backend directory:**
   ```bash
   cd /Users/anshumanpandey/antigravity-projects/Sathi/backend
   ```
   - **What it does:** Navigates to `Dockerfile` and `docker-compose.yml`.

2. **Create your local `.env` file:**
   ```bash
   cp .env.example .env
   ```
   - **What it does:** Copies dev defaults (`DEBUG=true`, local Postgres/Redis URLs, dev JWT key) from [.env.example](file:///Users/anshumanpandey/antigravity-projects/Sathi/backend/.env.example).

3. **Verify Colima is running:**
   ```bash
   colima status
   ```
   - **What it does:** Confirms the Docker VM is active (if not, run `colima start`).

4. **Build and start all 6 containers:**
   ```bash
   docker compose up --build
   ```
   *(Use `docker compose up -d --build` to run in the background.)*
   - **`--build`:** Rebuilds the Python image whenever code or `pyproject.toml` changes.
   - **`postgres` (`5432`):** Starts PostgreSQL 16; on first boot it automatically runs [database-schema.sql](file:///Users/anshumanpandey/antigravity-projects/Sathi/database-schema.sql) to create all 27 tables and persists data in the `pgdata` volume.
   - **`redis` (`6379`):** Starts Redis 7 for the ARQ background job queue.
   - **`api-server` (`8000`):** Runs `uvicorn app.main:app` for REST API requests and Swagger UI (`/docs`).
   - **`outbox-scheduler`:** Polls `postgres` for due voice calls and pending `outbox_events`, enqueueing jobs into `redis`.
   - **`job-worker`:** Runs `arq` workers to execute queued jobs (call initiation, notifications, emergency escalation).
   - **`voice-gateway` (`8001`):** Runs WebSocket audio streaming (`uvicorn app.voice_gateway:app`).

**Dev Endpoints:**
- **REST API:** `http://localhost:8000`
- **Swagger UI:** `http://localhost:8000/docs`
- **Health Check:** `http://localhost:8000/healthz`
- **Voice WebSocket:** `ws://localhost:8001/internal/voice/stream/{voice_call_id}`

---

### 2.3 Checking & Managing What Is Running in Colima / Docker

| Command | What It Does |
|---|---|
| `colima status` | Shows if the Colima Linux VM is running, architecture (`aarch64`), and Docker socket path. |
| `docker ps` | Lists all running containers, their uptime, and forwarded ports (`-a` includes stopped containers). |
| `docker compose ps` | Run inside `backend/` to inspect the status and health of the 6 Saathi containers. |
| `docker compose logs -f` | Streams live logs from all services (`Ctrl+C` exits without stopping containers). |
| `docker compose logs -f api-server` | Streams logs for a single service (`api-server`, `job-worker`, `postgres`, etc.). |
| `docker stats` | Shows live CPU, memory, and network usage per container. |
| `docker compose down` | Stops/removes containers while **keeping** database data in `pgdata`. |
| `docker compose down -v` | Stops containers **and deletes** `pgdata` so PostgreSQL resets completely fresh next start. |
| `colima stop` | Shuts down the Colima VM to free RAM/CPU. |

---

### 2.4 Backend in Dev — Option B: Local Python Processes (No Docker)

Use this when running PostgreSQL 16 and Redis 7 natively on macOS (e.g. via Homebrew):

1. **Create `.venv` and install dependencies:**
   ```bash
   cd /Users/anshumanpandey/antigravity-projects/Sathi/backend
   uv venv
   uv pip install -e ".[dev]"
   cp .env.example .env
   ```
   - **What it does:** Creates the Python virtualenv, installs all runtime/dev packages, and prepares `.env`. Update `DATABASE_URL` in `.env` if your local Postgres credentials differ.

2. **Run database migrations:**
   ```bash
   .venv/bin/alembic upgrade head
   ```
   - **What it does:** Applies migrations `0001` → `0003` to create all schema tables.

3. **Start the 4 process roles in separate terminals:**
   ```bash
   # Terminal 1: REST API Server (auto-reloads on code edits)
   .venv/bin/uvicorn app.main:app --reload --port 8000

   # Terminal 2: Outbox & Call Scheduler
   .venv/bin/python -m app.workers.scheduler

   # Terminal 3: ARQ Background Worker
   .venv/bin/arq app.workers.worker.WorkerSettings

   # Terminal 4: Real-Time Voice Media Gateway
   .venv/bin/uvicorn app.voice_gateway:app --reload --port 8001
   ```

---

### 2.5 Backend in Dev — Option C: Quick API-Only Boot (SQLite)

Useful for fast REST API / Swagger UI testing without Postgres or Redis:

```bash
cd /Users/anshumanpandey/antigravity-projects/Sathi/backend
DATABASE_URL="sqlite+aiosqlite:///./saathi_dev.db" .venv/bin/alembic upgrade head
DEBUG=true DATABASE_URL="sqlite+aiosqlite:///./saathi_dev.db" .venv/bin/uvicorn app.main:app --reload --port 8000
```
- **Step 1:** Creates `saathi_dev.db` and applies all Alembic table migrations.
- **Step 2:** Starts FastAPI with Swagger UI enabled at `http://localhost:8000/docs`. *(Note: background Redis workers are inactive in SQLite-only mode.)*

---

### 2.6 Android App in Dev

[app/build.gradle.kts](file:///Users/anshumanpandey/antigravity-projects/Sathi/android/app/build.gradle.kts) defaults to:
```kotlin
buildConfigField("String", "API_BASE_URL", "\"http://10.0.2.2:8000/api/v1/\"")
```
- **Why `10.0.2.2`?** In the Android Emulator, `10.0.2.2` forwards directly to your Mac's `localhost:8000`.

**Via Android Studio (Recommended):**
1. Open `/Users/anshumanpandey/antigravity-projects/Sathi/android`.
2. Let Gradle sync finish (Android Studio supplies its bundled JDK).
3. Select an Android Emulator (API 26+) and click **Run**.

**Via CLI:**
1. Install JDK 17 and set environment variables:
   ```bash
   brew install openjdk@17
   export JAVA_HOME=$(/usr/libexec/java_home -v 17)
   export ANDROID_HOME="$HOME/Library/Android/sdk"
   ```
   - **What it does:** Provides the Java 17 toolchain required by AGP 8.7 and points Gradle to your Android SDK.
2. Generate the wrapper and install onto a running emulator/device:
   ```bash
   cd /Users/anshumanpandey/antigravity-projects/Sathi/android
   gradle wrapper --gradle-version 8.9
   ./gradlew :app:installDebug
   ```
   - **What it does:** Generates `./gradlew`, builds the debug APK, and installs it via ADB.

**Physical Android Device over USB:**
```bash
adb reverse tcp:8000 tcp:8000
```
- **What it does:** Tunnels `http://localhost:8000` on the phone to your Mac's port `8000`. Update `API_BASE_URL` in `app/build.gradle.kts` to `"http://localhost:8000/api/v1/"` (or your Mac's LAN IP) and reinstall.

---

## 3. Production Setup (`prod`)

Production uses the exact same modular monolith codebase and container image, deployed with hardened configuration, managed databases, TLS termination, and independent scaling per process role (see [product-hld.md](file:///Users/anshumanpandey/antigravity-projects/Sathi/product-hld.md) Section 26 and [product-lld.md](file:///Users/anshumanpandey/antigravity-projects/Sathi/product-lld.md) Section 2).

### 3.1 Backend Environment & Secrets

Inject these environment variables via your secret manager (AWS Secrets Manager / GCP Secret Manager / Vault)—never commit production secrets or `.env` files:

```env
APP_NAME=Saathi API
APP_ENV=production
DEBUG=false
API_V1_PREFIX=/api/v1

DATABASE_URL=postgresql+asyncpg://<user>:<password>@<managed-postgres-host>:5432/saathi?ssl=require
REDIS_URL=rediss://:<password>@<managed-redis-host>:6379/0

# Generate with: openssl rand -hex 32
JWT_SECRET_KEY=<64-char-cryptographic-secret>
JWT_ALGORITHM=HS256
ACCESS_TOKEN_EXPIRE_MINUTES=15
REFRESH_TOKEN_EXPIRE_DAYS=30
GOOGLE_CLIENT_ID=<google-oauth-web-client-id>.apps.googleusercontent.com
```

- **`DEBUG=false`:** Automatically disables `/docs` and `/redoc` in [app/main.py](file:///Users/anshumanpandey/antigravity-projects/Sathi/backend/app/main.py).
- **`GOOGLE_CLIENT_ID`:** Google OAuth 2.0 **Web** client ID used to verify `id_token` audiences on `POST /api/v1/auth/google` (also set `GOOGLE_WEB_CLIENT_ID` in `android/gradle.properties` for Credential Manager on Android).
- **Separate environments:** Keep completely separate databases, Redis instances, JWT keys, and provider keys across `dev`, `staging`, and `prod`.

---

### 3.2 Building & Deploying the Backend Containers

1. **Build and push the production image (targeting `linux/amd64` or `linux/arm64` depending on your cloud nodes):**
   ```bash
   cd /Users/anshumanpandey/antigravity-projects/Sathi/backend
   docker build --platform linux/amd64 -t <registry>/saathi-backend:v0.1.0 .
   docker push <registry>/saathi-backend:v0.1.0
   ```
   - **What it does:** Builds a minimal Python 3.12 production container without dev/test dependencies (`pytest`, `ruff`, `aiosqlite`).

2. **Initialize / migrate the production PostgreSQL database (one-off pre-deploy job):**
   - For a **brand-new empty database**, apply [database-schema.sql](file:///Users/anshumanpandey/antigravity-projects/Sathi/database-schema.sql) (which includes PostgreSQL-specific `CITEXT`, E.164 regex checks, partial unique indexes, and `updated_at` triggers), then stamp Alembic at head:
     ```bash
     psql "$PROD_DATABASE_URL" -f ../database-schema.sql
     alembic stamp head
     ```
   - For **subsequent releases**, run Alembic migrations before rolling out new application replicas:
     ```bash
     alembic upgrade head
     ```
   - **What it does:** Ensures schema changes are applied transactionally once rather than concurrently by multiple API pods.

3. **Run the 4 production process roles from `<registry>/saathi-backend:v0.1.0`:**

   | Service Role | Container Command | Scaling & Networking Notes |
   |---|---|---|
   | **`api-server`** | `uvicorn app.main:app --host 0.0.0.0 --port 8000 --workers 4` | Stateless HTTP; scale horizontally behind an HTTPS Load Balancer (`https://api.saathi.care`). Health check: `GET /healthz`. |
   | **`outbox-scheduler`** | `python -m app.workers.scheduler` | **Run as a single replica** (or leader-locked) so due schedules are polled cleanly without contention. |
   | **`job-worker`** | `arq app.workers.worker.WorkerSettings` | Scale horizontally based on Redis queue depth (handles outbound calls, retries, FCM/SMS, emergency escalation). |
   | **`voice-gateway`** | `uvicorn app.voice_gateway:app --host 0.0.0.0 --port 8001` | Scale based on concurrent active calls behind a `wss://` WebSocket-capable load balancer. Health check: `GET /healthz`. |

4. **Production Security & Operations Checklist:**
   - Terminate **TLS 1.2+** (`https://` and `wss://`) at the API Gateway / Load Balancer; block direct public access to ports `5432` and `6379`.
   - Enable encryption at rest and automated encrypted snapshots on Managed PostgreSQL.
   - Replace stub adapters in `app/infrastructure/` (`StubTelephonyProvider`, `StubSTTProvider`, `StubTTSProvider`, `StubLLMProvider`, `StubPushProvider`, `StubSMSProvider`) with production provider implementations and configure webhook signature verification.
   - Monitor `GET /healthz`, API P95 latency, queue depth, dead-letter/failed `outbox_events` (`status = 'failed'`), and emergency dispatch delivery statuses.

---

### 3.3 Production Android Release Build

1. **Point release builds to HTTPS production API and disable cleartext traffic:**
   - In [app/build.gradle.kts](file:///Users/anshumanpandey/antigravity-projects/Sathi/android/app/build.gradle.kts), configure `buildTypes.release` to override `API_BASE_URL` with `"https://api.saathi.care/api/v1/"`.
   - In [AndroidManifest.xml](file:///Users/anshumanpandey/antigravity-projects/Sathi/android/app/src/main/AndroidManifest.xml), remove `android:usesCleartextTraffic="true"` for release (or move it into a `src/debug/AndroidManifest.xml` overlay so release builds enforce HTTPS only).

2. **Configure a release signing keystore** (stored securely outside git, e.g. CI secrets):
   - Add `signingConfigs.release` in `app/build.gradle.kts` referencing your `.jks`/`.keystore` file and passwords via environment variables.

3. **Build the signed Android App Bundle (`.aab`) for Play Store distribution:**
   ```bash
   cd /Users/anshumanpandey/antigravity-projects/Sathi/android
   ./gradlew :app:bundleRelease
   ```
   - **What it does:** Compiles with R8 shrinking/obfuscation (`isMinifyEnabled = true` and [proguard-rules.pro](file:///Users/anshumanpandey/antigravity-projects/Sathi/android/app/proguard-rules.pro) are already configured) and outputs `app/build/outputs/bundle/release/app-release.aab`.

---

## 4. Running Automated Checks & CI/CD

### Backend Lint & Tests
```bash
cd /Users/anshumanpandey/antigravity-projects/Sathi/backend
.venv/bin/ruff check app tests migrations
.venv/bin/pytest -v
```
- `ruff check ...`: Enforces formatting, imports, and static lint rules.
- `pytest -v`: Runs all API, RBAC/consent, outbox, voice gateway WebSocket, emergency escalation, and Alembic round-trip tests in-memory using SQLite.

### Android Unit Tests & Lint
```bash
cd /Users/anshumanpandey/antigravity-projects/Sathi/android
./gradlew :app:testDebugUnitTest :app:lintDebug
```
- `:app:testDebugUnitTest`: Runs JVM unit tests.
- `:app:lintDebug`: Runs Android Lint checks (accessibility, locale formatting, manifest, SDK compatibility).

### GitHub Actions CI
Every push or pull request to `main` automatically runs both suites via [.github/workflows/ci.yml](file:///Users/anshumanpandey/antigravity-projects/Sathi/.github/workflows/ci.yml).
