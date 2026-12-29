#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
IMAGE_TAG="${IMAGE_TAG:-chpg-notebook:ci-smoke}"
SKIP_BUILD=false
SMOKE_PORT="${SMOKE_PORT:-18888}"
SMOKE_AUTH_PORT="${SMOKE_AUTH_PORT:-18889}"
CONTAINER_NAME="chpg-notebook-smoke-$$"
AUTH_CONTAINER_NAME="chpg-notebook-smoke-auth-$$"
TMP_DIR="$(mktemp -d)"

for arg in "$@"; do
    case "$arg" in
        --skip-build)
            SKIP_BUILD=true
            ;;
        --image=*)
            IMAGE_TAG="${arg#*=}"
            ;;
        *)
            echo "Usage: $0 [--skip-build] [--image=<tag>]" >&2
            exit 2
            ;;
    esac
done

cleanup() {
    docker rm -f "${CONTAINER_NAME}" "${AUTH_CONTAINER_NAME}" >/dev/null 2>&1 || true
    rm -rf "${TMP_DIR}"
}
trap cleanup EXIT

wait_for_api() {
    local port="$1"
    local container="$2"
    for _ in $(seq 1 30); do
        if curl -fsS "http://127.0.0.1:${port}/api" >/dev/null 2>&1; then
            return 0
        fi
        sleep 1
    done
    echo "Error: Jupyter server (${container}) did not become ready on port ${port}" >&2
    docker logs "${container}" >&2 || true
    return 1
}

if [ "${SKIP_BUILD}" = false ]; then
    echo "==> Building Docker image (${IMAGE_TAG})..."
    docker build -t "${IMAGE_TAG}" "${ROOT_DIR}"
fi

echo "==> [1/5] Checking container user, JDK 17, MyBinder notebook binary, IJAVA_CLASSPATH, and pgv bundle..."
docker run --rm -i "${IMAGE_TAG}" bash -euo pipefail -s <<'EOF'
    test "$(id -un)" = "jovyan"
    java_ver="$(java -version 2>&1)"
    grep -qE 'version "17\.' <<< "${java_ver}"
    jupyter lab --version >/dev/null
    jupyter notebook --version >/dev/null
    test -f "${VIRTUAL_ENV}/etc/jupyter/jupyter_server_config.py"
    test -f "${VIRTUAL_ENV}/share/jupyter/lab/settings/overrides.json"
    test -f "${HOME}/.jupyter/custom/custom.css"
    python3 -c '
import json, os
p = os.path.join(os.environ["VIRTUAL_ENV"], "share/jupyter/lab/settings/overrides.json")
with open(p, "r", encoding="utf-8") as fh:
    d = json.load(fh)
notif = d["@jupyterlab/apputils-extension:notification"]
assert notif["fetchNews"] == "false", notif
assert notif["checkForUpdates"] is False, notif
'
    test -f "/opt/chpg-data/xinu.dgb"
    test -f "${HOME}/data/xinu.dgb"
    test -f "${HOME}/pgv/dist/standalone/pgv-bundle.js"
    test -n "${IJAVA_CLASSPATH}"
    IFS=":" read -ra entries <<< "${IJAVA_CLASSPATH}"
    for entry in "${entries[@]}"; do
        compgen -G "${entry}" >/dev/null || { echo "Missing classpath entry: ${entry}" >&2; exit 1; }
    done
    kernels="$(jupyter kernelspec list)"
    grep -q "java" <<< "${kernels}"
EOF

echo "==> [2/5] Executing GettingStarted.ipynb offline (--network=none, matching MyBinder runtime) via real IJava kernel..."
chmod 777 "${TMP_DIR}"
docker run --rm \
    --network=none \
    -v "${TMP_DIR}:/tmp/smoke-out" \
    "${IMAGE_TAG}" \
    jupyter nbconvert \
        --to notebook \
        --execute /home/jovyan/GettingStarted.ipynb \
        --output /tmp/smoke-out/executed.ipynb \
        --ExecutePreprocessor.timeout=180

echo "==> [3/5] Validating executed notebook outputs & extracted PGV HTML..."
node "${ROOT_DIR}/scripts/verify-executed-notebook.mjs" \
    "${TMP_DIR}/executed.ipynb" \
    "${TMP_DIR}/getting-started-pgv.html"

if [ -d "${ROOT_DIR}/pgv/node_modules/playwright" ]; then
    echo "==> [3b/5] Rendering extracted GettingStarted.ipynb PGV HTML in real headless Chromium..."
    node "${ROOT_DIR}/scripts/test-browser.mjs" --html "${TMP_DIR}/getting-started-pgv.html"
fi

echo "==> [4/5] Verifying MyBinder entrypoint (jupyter notebook), live Notebook 7 mobile & JupyterLab UI, custom CSS, and disabled announcements..."
docker run -d \
    --name "${CONTAINER_NAME}" \
    -e JUPYTER_ALLOW_UNAUTHENTICATED=true \
    -p "127.0.0.1:${SMOKE_PORT}:8888" \
    "${IMAGE_TAG}" \
    jupyter notebook --ip=0.0.0.0 --port=8888 --no-browser >/dev/null

wait_for_api "${SMOKE_PORT}" "${CONTAINER_NAME}"
server_logs="$(docker logs "${CONTAINER_NAME}" 2>&1)"
if grep -qE "error linking extension|TraitError" <<< "${server_logs}"; then
    echo "Error: Jupyter server logged extension linking failure:" >&2
    echo "${server_logs}" >&2
    exit 1
fi
curl -fsS "http://127.0.0.1:${SMOKE_PORT}/api/status" >/dev/null
kernelspecs_json="$(curl -fsS "http://127.0.0.1:${SMOKE_PORT}/api/kernelspecs")"
grep -q '"java"' <<< "${kernelspecs_json}"
lab_html="$(curl -fsS "http://127.0.0.1:${SMOKE_PORT}/lab")"
grep -qE '"news":\s*\{\s*"disabled":\s*true\s*\}' <<< "${lab_html}"
nb_html="$(curl -fsS "http://127.0.0.1:${SMOKE_PORT}/notebooks/GettingStarted.ipynb")"
grep -q 'jupyter-config-data' <<< "${nb_html}"
custom_css="$(curl -fsS "http://127.0.0.1:${SMOKE_PORT}/custom/custom.css")"
grep -q 'pointer: coarse' <<< "${custom_css}"

if [ -d "${ROOT_DIR}/pgv/node_modules/playwright" ]; then
    echo "==> [4b/5] Verifying live Notebook 7 (mobile 390x844) & JupyterLab 4 (desktop) UI in headless Chromium..."
    node "${ROOT_DIR}/scripts/test-jupyter-ui.mjs" --base-url "http://127.0.0.1:${SMOKE_PORT}"
fi

echo "==> [5/5] Verifying default CMD (jupyter lab) in self-hosted password-protected mode..."
docker run -d \
    --name "${AUTH_CONTAINER_NAME}" \
    -e JUPYTER_ALLOW_UNAUTHENTICATED=true \
    -e JUPYTER_PASSWORD=ci-smoke-secret \
    -p "127.0.0.1:${SMOKE_AUTH_PORT}:8888" \
    "${IMAGE_TAG}" >/dev/null

wait_for_api "${SMOKE_AUTH_PORT}" "${AUTH_CONTAINER_NAME}"
auth_logs="$(docker logs "${AUTH_CONTAINER_NAME}" 2>&1)"
if grep -qE "error linking extension|TraitError" <<< "${auth_logs}"; then
    echo "Error: Password-protected JupyterLab server logged extension linking failure:" >&2
    echo "${auth_logs}" >&2
    exit 1
fi
status_code="$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:${SMOKE_AUTH_PORT}/api/status")"
if [ "${status_code}" != "403" ]; then
    echo "Error: Expected HTTP 403 on /api/status with JUPYTER_PASSWORD set, got ${status_code}" >&2
    docker logs "${AUTH_CONTAINER_NAME}" >&2 || true
    exit 1
fi
kernels_code="$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:${SMOKE_AUTH_PORT}/api/kernelspecs")"
if [ "${kernels_code}" != "403" ]; then
    echo "Error: Expected HTTP 403 on /api/kernelspecs with JUPYTER_PASSWORD set, got ${kernels_code}" >&2
    docker logs "${AUTH_CONTAINER_NAME}" >&2 || true
    exit 1
fi

echo "==> All Docker + MyBinder + IJava + GettingStarted.ipynb + live UI + JupyterLab (unauth & password) smoke checks passed."
