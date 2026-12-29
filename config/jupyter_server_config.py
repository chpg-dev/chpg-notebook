"""Jupyter Server configuration supporting MyBinder, local Docker Compose, and self-hosted deployments.

Auth precedence (CLI flags from BinderHub / users always take highest precedence):
1. JUPYTER_PASSWORD_HASH       - Pre-hashed password (e.g. from `jupyter server password` or `passwd()`).
2. JUPYTER_PASSWORD            - Plaintext password hashed with Argon2 at container startup.
3. JUPYTER_TOKEN               - Static access token.
4. JUPYTER_ALLOW_UNAUTHENTICATED=true - Disable token/password auth (intended for loopback local dev).
5. Default (none set)          - Jupyter Server generates a secure random one-time token.

Optional reverse-proxy settings for self-hosted deployments:
- JUPYTER_BASE_URL             - URL prefix (e.g. `/notebooks`).
- JUPYTER_ALLOW_ORIGIN         - CORS origin header (e.g. `https://example.com`).
- JUPYTER_TRUST_XHEADERS=true  - Trust X-Forwarded-* headers from a reverse proxy.
"""

import os
from jupyter_server.auth import passwd

c = get_config()  # noqa: F821


def _env_truthy(name: str) -> bool:
    return os.environ.get(name, "").strip().lower() in ("1", "true", "yes")


password_hash = os.environ.get("JUPYTER_PASSWORD_HASH", "").strip()
password = os.environ.get("JUPYTER_PASSWORD", "")
token = os.environ.get("JUPYTER_TOKEN", "").strip()

if password_hash:
    c.PasswordIdentityProvider.hashed_password = password_hash
    c.IdentityProvider.token = ""
elif password:
    c.PasswordIdentityProvider.hashed_password = passwd(password)
    c.IdentityProvider.token = ""
elif token:
    c.IdentityProvider.token = token
elif _env_truthy("JUPYTER_ALLOW_UNAUTHENTICATED"):
    c.IdentityProvider.token = ""

base_url = os.environ.get("JUPYTER_BASE_URL", "").strip()
if base_url:
    c.ServerApp.base_url = base_url

allow_origin = os.environ.get("JUPYTER_ALLOW_ORIGIN", "").strip()
if allow_origin:
    c.ServerApp.allow_origin = allow_origin

if _env_truthy("JUPYTER_TRUST_XHEADERS"):
    c.ServerApp.trust_xheaders = True

# Disable first-launch Jupyter announcements / update checks
c.LabApp.news_url = None
c.LabApp.check_for_updates_class = "jupyterlab.NeverCheckForUpdate"
c.JupyterNotebookApp.news_url = None
c.JupyterNotebookApp.check_for_updates_class = "jupyterlab.NeverCheckForUpdate"

# Load mobile-friendly responsive overrides from ~/.jupyter/custom/custom.css
c.LabApp.custom_css = True
c.JupyterNotebookApp.custom_css = True
