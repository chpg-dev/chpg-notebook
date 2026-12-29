# chpg-notebook

[![CI](https://github.com/chpg-dev/chpg-notebook/actions/workflows/ci.yml/badge.svg)](https://github.com/chpg-dev/chpg-notebook/actions/workflows/ci.yml)
[![Launch Binder](https://mybinder.org/badge_logo.svg)](https://mybinder.org/v2/gh/chpg-dev/chpg-notebook/main)
[![Launch Binder Lab](https://mybinder.org/badge_logo.svg)](https://mybinder.org/v2/gh/chpg-dev/chpg-notebook/main?urlpath=lab)

Interactive JupyterLab environment for exploring and visualizing program graphs with **[pg](https://github.com/benjholla/pg)** (Java property graph engine), **[pgv](https://github.com/benjholla/pgv)** (`@pgv/graph-core` interactive visualizer), and the **IJava** Jupyter kernel.

Works on [MyBinder](https://mybinder.org/) in the browser or locally with Docker Compose.

## Architecture

| Component | Role |
|---|---|
| `pg/` (submodule) | Java property graph engine (`pg-api`, `pg-global`, `pg-multiverse`, `pg-io`, `pg-algorithm`) |
| `pgv/` (submodule) | TypeScript graph layout & SVG/HTML renderer built into `pgv/dist/standalone/pgv-bundle.js` |
| `pgv-display/` | Thin Java-to-Jupyter HTML bridge (`dev.chpg.notebook.ui.PGV.show(graph)`) |
| `GettingStarted.ipynb` | Walkthrough notebook that auto-downloads `xinu.dgb`, queries `GlobalGraph` & `UniverseGraph`, and renders inline with `PGV.show(...)` |

## Prerequisites

- Git
- Docker & Docker Compose

## Quick Start (Docker Compose)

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

4. Open `GettingStarted.ipynb` and run all cells. The notebook automatically downloads the cached Xinu OS sample graph (`https://data.chpg.dev/xinu.dgb`) into `data/xinu.dgb` on first run.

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

# 4. Run full Docker + IJava kernel + GettingStarted.ipynb + JupyterLab smoke test
./scripts/smoke-test-docker.sh
```
