# chpg-notebook

[![CI](https://github.com/chpg-dev/chpg-notebook/actions/workflows/ci.yml/badge.svg)](https://github.com/chpg-dev/chpg-notebook/actions/workflows/ci.yml)
[![Launch Binder](https://mybinder.org/badge_logo.svg)](https://mybinder.org/v2/gh/chpg-dev/chpg-notebook/main?urlpath=notebooks/GettingStarted.ipynb)
[![Launch Binder Lab](https://mybinder.org/badge_logo.svg)](https://mybinder.org/v2/gh/chpg-dev/chpg-notebook/main?urlpath=lab/tree/GettingStarted.ipynb)

Interactive JupyterLab environment for exploring and visualizing program graphs with **[pg](https://github.com/benjholla/pg)** (Java property graph engine), **[pgv](https://github.com/benjholla/pgv)** (`@pgv/graph-core` interactive visualizer), and the **IJava** Jupyter kernel.

Supports zero-config online demos on **[MyBinder](https://mybinder.org/) / BinderHub**, local development via **Docker Compose**, and **self-hosted deployments** with optional password/token authentication and reverse-proxy configuration.

## Architecture

| Component | Role |
|---|---|
| `pg/` (submodule) | Java property graph engine (`pg-api`, `pg-global`, `pg-multiverse`, `pg-io`, `pg-algorithm`) |
| `pgv/` (submodule) | TypeScript graph layout & SVG/HTML renderer built into `pgv/dist/standalone/pgv-bundle.js` |
| `pgv-display/` | Thin Java-to-Jupyter HTML bridge (`dev.chpg.notebook.ui.PGV.show(graph)`) |
| `config/` | Jupyter server auth/reverse-proxy config, first-launch notification overrides, and mobile-friendly CSS |
| `GettingStarted.ipynb` | Walkthrough notebook that auto-downloads `xinu.dgb`, queries `GlobalGraph` & `UniverseGraph`, and renders inline with `PGV.show(...)` |

## Prerequisites

- Git
- Docker & Docker Compose

## Quick Start (Local Docker Compose)

1. Clone the repository with its submodules:

   ```bash
   git clone --recurse-submodules https://github.com/chpg-dev/chpg-notebook.git
   cd chpg-notebook
   ```

   If you already cloned without submodules (or are updating an existing clone whose submodule URLs changed):

   ```bash
   git submodule sync --recursive
   git submodule update --init --recursive
   ```

2. Build and start JupyterLab:

   ```bash
   docker compose up --build
   ```

   After the first build, `docker compose up` starts immediately using the pre-built image; re-run with `--build` after pulling code or submodule updates.

3. Open JupyterLab in your browser at:

   ```text
   http://127.0.0.1:8888/lab
   ```

   By default, `docker compose` binds only to `127.0.0.1:8888` with no password prompt for convenient local development.

4. Open `GettingStarted.ipynb` and run all cells. The notebook automatically downloads the cached Xinu OS sample graph (`https://data.chpg.dev/xinu.dgb`) into `data/xinu.dgb` on first run.

## Deployment Modes

### Online Demo (MyBinder / BinderHub)

Click either **Launch Binder** badge above to launch a hosted session with no setup—**Launch Binder** opens the streamlined single-document Notebook 7 view directly to `GettingStarted.ipynb` (recommended on phones/tablets), while **Launch Binder Lab** opens the full JupyterLab IDE. The `Dockerfile` satisfies Binder's `repo2docker` contract (`NB_USER=jovyan`, `NB_UID=1000`, `jupyterlab` + `notebook` installed, pre-built artifacts in `$HOME`, `IJAVA_CLASSPATH` baked into `ENV`, and first-launch news/update prompts pre-disabled). BinderHub overrides `CMD` with its own per-session token, so no static password is set or needed.

### Self-Hosted Deployments (Optional Password / Token / Reverse Proxy)

When exposing the notebook beyond `127.0.0.1` (for example on a VPS, LAN server, or behind Caddy/Nginx/Traefik/Cloudflare Tunnel), configure authentication via environment variables or a local `.env` file (gitignored):

```dotenv
# Enable password authentication (automatically overrides JUPYTER_ALLOW_UNAUTHENTICATED=true)
JUPYTER_PASSWORD=change-me-to-a-strong-password
# Or prefer a pre-hashed Argon2 password instead of plaintext:
# JUPYTER_PASSWORD_HASH=argon2:$argon2id$...

# Optional: expose on all interfaces (default is 127.0.0.1, ideal behind a local reverse proxy)
JUPYTER_BIND=0.0.0.0
JUPYTER_PORT=8888

# Optional reverse-proxy settings
# JUPYTER_BASE_URL=/notebooks
# JUPYTER_ALLOW_ORIGIN=https://notebooks.example.com
# JUPYTER_TRUST_XHEADERS=true
```

Then start with:

```bash
docker compose up -d --build
```

To generate a pre-hashed Argon2 password for `JUPYTER_PASSWORD_HASH`:

```bash
docker compose run --rm notebook python3 -c "from jupyter_server.auth import passwd; print(passwd())"
```

| Environment Variable | Default (`docker-compose.yml`) | Description |
|---|---|---|
| `JUPYTER_PASSWORD_HASH` | *(unset)* | Pre-hashed password (highest auth precedence). Disables token login. |
| `JUPYTER_PASSWORD` | *(unset)* | Plaintext password hashed with Argon2 at container startup. Disables token login. |
| `JUPYTER_TOKEN` | *(unset)* | Static access token (used if neither password variable is set). |
| `JUPYTER_ALLOW_UNAUTHENTICATED` | `true` *(unset in raw `docker run`)* | Disables auth when no password/token is configured. Raw `docker run` defaults to a secure random one-time token printed in logs. |
| `JUPYTER_BIND` | `127.0.0.1` | Host interface to bind (`0.0.0.0` for remote/LAN access). |
| `JUPYTER_PORT` | `8888` | Host port mapped to container port `8888`. |
| `JUPYTER_BASE_URL` | `/` | URL prefix when hosted under a subpath behind a reverse proxy. |
| `JUPYTER_ALLOW_ORIGIN` | *(unset)* | `ServerApp.allow_origin` CORS setting for reverse proxies. |
| `JUPYTER_TRUST_XHEADERS` | `false` | Set to `true` to trust `X-Forwarded-*` headers from a reverse proxy. |

## Sample Data & Custom `.dgb` Files

- **Sample dataset:** `https://data.chpg.dev/xinu.dgb` (downloaded automatically by `GettingStarted.ipynb` into `data/xinu.dgb`).
- **Custom datasets:** Place or upload `.dgb` (Direct Graph Buffer) files into `data/` (persisted via Docker bind mount). DGB files can be exported from Atlas using [chpg-atlas](https://github.com/benjholla/chpg-atlas).
- **Notebook persistence:** `GettingStarted.ipynb` runs from the container image (so executing it will not dirty your host git working tree). Save custom notebooks in `notebooks/` to persist them on your host across container restarts.

## Local Development & Testing

Host requirements: JDK 17, Node.js 22+, `pnpm` (v10+), Docker (for Step 4), and a Bash shell (Git Bash or WSL on Windows).

```bash
# 1. Build pg core modules, pgv standalone bundle, and pgv-display
./postBuild

# 2. Run Java unit tests + JSDOM end-to-end integration tests
(cd pgv-display && ./gradlew test)

# 3. Run real Chromium browser integration tests (Playwright via pgv)
#    On Linux, pass --with-deps on first install; on macOS/Windows, omit --with-deps.
(cd pgv && pnpm exec playwright install --with-deps chromium)
(cd pgv-display && ./gradlew generateBrowserFixtures)
node scripts/test-browser.mjs

# 4. Run full Docker + MyBinder + IJava + GettingStarted.ipynb + JupyterLab (unauth & password) smoke test
./scripts/smoke-test-docker.sh
```
