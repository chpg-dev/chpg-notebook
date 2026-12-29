#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
IMAGE_TAG="${IMAGE_TAG:-chpg-notebook:ci-smoke}"
SKIP_BUILD=false
SMOKE_PORT="${SMOKE_PORT:-18888}"
CONTAINER_NAME="chpg-notebook-smoke-$$"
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
    docker rm -f "${CONTAINER_NAME}" >/dev/null 2>&1 || true
    rm -rf "${TMP_DIR}"
}
trap cleanup EXIT

if [ "${SKIP_BUILD}" = false ]; then
    echo "==> Building Docker image (${IMAGE_TAG})..."
    docker build -t "${IMAGE_TAG}" "${ROOT_DIR}"
fi

echo "==> [1/4] Checking container user, JDK 17, IJAVA_CLASSPATH, and pgv standalone bundle..."
docker run --rm "${IMAGE_TAG}" bash -euo pipefail -c '
    test "$(id -un)" = "jovyan"
    java_ver="$(java -version 2>&1)"
    grep -qE "version \"17\." <<< "${java_ver}"
    test -f "${HOME}/pgv/dist/standalone/pgv-bundle.js"
    test -n "${IJAVA_CLASSPATH}"
    IFS=":" read -ra entries <<< "${IJAVA_CLASSPATH}"
    for entry in "${entries[@]}"; do
        compgen -G "${entry}" >/dev/null || { echo "Missing classpath entry: ${entry}" >&2; exit 1; }
    done
    kernels="$(jupyter kernelspec list)"
    grep -q "java" <<< "${kernels}"
'

echo "==> [2/4] Executing GettingStarted.ipynb via real IJava kernel (downloading xinu.dgb from https://data.chpg.dev/xinu.dgb)..."
chmod 777 "${TMP_DIR}"
docker run --rm \
    -v "${TMP_DIR}:/tmp/smoke-out" \
    "${IMAGE_TAG}" \
    jupyter nbconvert \
        --to notebook \
        --execute /home/jovyan/GettingStarted.ipynb \
        --output /tmp/smoke-out/executed.ipynb \
        --ExecutePreprocessor.timeout=180

echo "==> [3/4] Validating executed notebook outputs & extracted PGV HTML..."
node "${ROOT_DIR}/scripts/verify-executed-notebook.mjs" \
    "${TMP_DIR}/executed.ipynb" \
    "${TMP_DIR}/getting-started-pgv.html"

if [ -d "${ROOT_DIR}/pgv/node_modules/playwright" ]; then
    echo "==> [3b/4] Rendering extracted GettingStarted.ipynb PGV HTML in real headless Chromium..."
    node "${ROOT_DIR}/scripts/test-browser.mjs" --html "${TMP_DIR}/getting-started-pgv.html"
fi

echo "==> [4/4] Starting JupyterLab server and verifying HTTP endpoints..."
docker run -d \
    --name "${CONTAINER_NAME}" \
    -p "127.0.0.1:${SMOKE_PORT}:8888" \
    "${IMAGE_TAG}" >/dev/null

ready=false
for _ in $(seq 1 30); do
    if curl -fsS "http://127.0.0.1:${SMOKE_PORT}/api/status" >/dev/null 2>&1; then
        ready=true
        break
    fi
    sleep 1
done

if [ "${ready}" != true ]; then
    echo "Error: JupyterLab did not become ready on port ${SMOKE_PORT}" >&2
    docker logs "${CONTAINER_NAME}" >&2 || true
    exit 1
fi

kernelspecs_json="$(curl -fsS "http://127.0.0.1:${SMOKE_PORT}/api/kernelspecs")"
grep -q '"java"' <<< "${kernelspecs_json}"
curl -fsS -o /dev/null "http://127.0.0.1:${SMOKE_PORT}/lab"

echo "==> All Docker + IJava + GettingStarted.ipynb + JupyterLab smoke checks passed."
