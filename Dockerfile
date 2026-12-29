FROM eclipse-temurin:17-jdk-jammy

# Install system dependencies (Python for JupyterLab, curl/unzip/git for toolchain)
RUN apt-get update && apt-get install -y --no-install-recommends \
    ca-certificates \
    curl \
    git \
    gnupg \
    python3 \
    python3-pip \
    python3-venv \
    unzip \
    && rm -rf /var/lib/apt/lists/*

# Install Node.js 22 LTS and pnpm (required to build @pgv/graph-core standalone bundle)
RUN curl -fsSL https://deb.nodesource.com/setup_22.x | bash - \
    && apt-get install -y --no-install-recommends nodejs \
    && npm install -g pnpm@10 \
    && rm -rf /var/lib/apt/lists/*

# Create non-root jovyan user for MyBinder and Docker Compose compatibility
ARG NB_USER=jovyan
ARG NB_UID=1000
ENV USER=${NB_USER} \
    NB_UID=${NB_UID} \
    HOME=/home/${NB_USER} \
    VIRTUAL_ENV=/opt/venv

RUN adduser --disabled-password \
    --gecos "Default user" \
    --uid ${NB_UID} \
    ${NB_USER}

# Create Python virtual environment for JupyterLab and IJava kernel
RUN python3 -m venv "${VIRTUAL_ENV}" \
    && chown -R ${NB_UID}:${NB_UID} "${VIRTUAL_ENV}"
ENV PATH="${VIRTUAL_ENV}/bin:${PATH}"

USER ${NB_USER}
WORKDIR ${HOME}

# Install JupyterLab 4, Notebook 7 (required by MyBinder launcher), and nbconvert
RUN pip install --no-cache-dir "jupyterlab>=4,<5" "notebook>=7,<8" "nbconvert>=7,<8"

# Install Spencer Park's IJava kernel into the venv (--sys-prefix works for any UID)
RUN curl -fsSL https://github.com/SpencerPark/IJava/releases/download/v1.3.0/ijava-1.3.0.zip -o /tmp/ijava.zip \
    && unzip -q /tmp/ijava.zip -d /tmp/ijava-kernel \
    && python3 /tmp/ijava-kernel/install.py --sys-prefix \
    && rm -rf /tmp/ijava.zip /tmp/ijava-kernel

# Configure IJava classpath for pg, pg-algorithm, and pgv-display
ENV IJAVA_CLASSPATH="${HOME}/pg/pg-api/build/libs/*:${HOME}/pg/pg-global/build/libs/*:${HOME}/pg/pg-multiverse/build/libs/*:${HOME}/pg/pg-io/build/libs/*:${HOME}/pg/pg-algorithm/build/libs/*:${HOME}/pgv-display/build/libs/*"

# Copy repository (including submodules) and build all notebook dependencies into the image
COPY --chown=${NB_UID}:${NB_UID} . ${HOME}

RUN mkdir -p "${HOME}/data" "${HOME}/notebooks" "${VIRTUAL_ENV}/etc/jupyter" \
    && cp "${HOME}/config/jupyter_server_config.py" "${VIRTUAL_ENV}/etc/jupyter/jupyter_server_config.py" \
    && chmod +x "${HOME}/postBuild" "${HOME}/pg/gradlew" "${HOME}/pgv-display/gradlew" \
    && GRADLE_OPTS="-Dorg.gradle.daemon=false" ./postBuild \
    && rm -rf "${HOME}/pgv/node_modules" "${HOME}/.local/share/pnpm/store" "${HOME}/.gradle/caches"

EXPOSE 8888

# /api returns HTTP 200 both with and without password/token authentication enabled
HEALTHCHECK --interval=30s --timeout=5s --start-period=15s --retries=3 \
    CMD curl -fsS http://127.0.0.1:8888/api >/dev/null || exit 1

CMD ["jupyter", "lab", "--ip=0.0.0.0", "--port=8888", "--no-browser"]
