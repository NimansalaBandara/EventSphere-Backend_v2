"""
Local test token issuer for DAST (IS4660 Group 13, Policy 2.1 - Kumara Y.M.I.U.S.)

Stands in for Supabase Auth inside the CI test environment only:
  * generates a throwaway RSA key pair on start-up (never committed, never reused),
  * serves its public key as a JWKS at /auth/v1/.well-known/jwks.json,
  * lets the test scripts mint JWTs shaped like Supabase access tokens.

The backend is pointed at this issuer through environment variables in the
DAST workflow, so no real Supabase project, account or token is involved.

Usage:
    python mock_issuer.py serve          # start the JWKS server on port 9999
    from mock_issuer import mint          # mint a token in another script
"""
import base64
import json
import os
import sys
import time
import uuid
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

import jwt  # PyJWT
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa

OUT = Path(__file__).resolve().parent / "out"
KEY_FILE = OUT / "issuer-test-key.pem"   # throwaway key, lives only in the CI workspace
PORT = int(os.environ.get("MOCK_ISSUER_PORT", "9999"))
ISSUER = f"http://localhost:{PORT}/auth/v1"
KID = "dast-test-key"


def _b64(n: int) -> str:
    raw = n.to_bytes((n.bit_length() + 7) // 8, "big")
    return base64.urlsafe_b64encode(raw).rstrip(b"=").decode()


def _load_or_create_key():
    OUT.mkdir(parents=True, exist_ok=True)
    if KEY_FILE.exists():
        return serialization.load_pem_private_key(KEY_FILE.read_bytes(), password=None)
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    KEY_FILE.write_bytes(key.private_bytes(
        serialization.Encoding.PEM,
        serialization.PrivateFormat.PKCS8,
        serialization.NoEncryption()))
    return key


def jwks() -> dict:
    pub = _load_or_create_key().public_key().public_numbers()
    return {"keys": [{"kty": "RSA", "use": "sig", "alg": "RS256", "kid": KID,
                      "n": _b64(pub.n), "e": _b64(pub.e)}]}


def mint(sub: str, email: str, ttl_seconds: int = 3600) -> str:
    """Mint a Supabase-shaped access token for the given user id (JWT 'sub')."""
    now = int(time.time())
    claims = {
        "iss": ISSUER, "sub": sub, "aud": "authenticated", "role": "authenticated",
        "email": email, "iat": now, "exp": now + ttl_seconds, "session_id": str(uuid.uuid4()),
    }
    pem = _load_or_create_key().private_bytes(
        serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())
    return jwt.encode(claims, pem, algorithm="RS256", headers={"kid": KID})


def mint_custom(sub: str, email: str, overrides: dict | None = None, remove: tuple = (),
                algorithm: str = "RS256", key=None) -> str:
    """Mint a deliberately invalid token for the Policy 2.2 token tests (group f).

    overrides: claims to change (e.g. aud, iss, exp); remove: claims to drop.
    algorithm/key: sign with another algorithm (e.g. HS256 with a guessed secret).
    algorithm "none" builds an unsigned token by hand.
    """
    now = int(time.time())
    claims = {"iss": ISSUER, "sub": sub, "aud": "authenticated", "role": "authenticated",
              "email": email, "iat": now, "exp": now + 3600, "session_id": str(uuid.uuid4())}
    claims.update(overrides or {})
    for name in remove:
        claims.pop(name, None)
    if algorithm == "none":
        enc = lambda d: base64.urlsafe_b64encode(json.dumps(d).encode()).rstrip(b"=").decode()  # noqa: E731
        return f"{enc({'alg': 'none', 'typ': 'JWT'})}.{enc(claims)}."
    if key is None:
        key = _load_or_create_key().private_bytes(
            serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())
    return jwt.encode(claims, key, algorithm=algorithm, headers={"kid": KID})


class _Handler(BaseHTTPRequestHandler):
    def do_GET(self):  # noqa: N802
        if self.path.rstrip("/") == "/auth/v1/.well-known/jwks.json":
            body = json.dumps(jwks()).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        else:
            self.send_response(404)
            self.end_headers()

    def log_message(self, fmt, *args):
        sys.stderr.write("[mock-issuer] " + fmt % args + "\n")


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] == "serve":
        _load_or_create_key()
        print(f"Mock issuer serving JWKS at {ISSUER}/.well-known/jwks.json", flush=True)
        HTTPServer(("127.0.0.1", PORT), _Handler).serve_forever()
    else:
        print(__doc__)
