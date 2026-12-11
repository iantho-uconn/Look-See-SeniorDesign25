import base64
import json
import os
import time
import urllib.error
import urllib.request
import uuid

import boto3
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec, utils

REGION = os.environ.get("AWS_REGION", "us-east-1")
SECRET_NAME = os.environ.get("APPLE_DEVICECHECK_SECRET", "LookSee/AppleDeviceCheck")
PROD_HOST = "api.devicecheck.apple.com"
SANDBOX_HOST = "api.development.devicecheck.apple.com"

_sm = boto3.client("secretsmanager", region_name=REGION)
_cached_cfg = None


def _get_cfg():
    global _cached_cfg
    if _cached_cfg is None:
        raw = _sm.get_secret_value(SecretId=SECRET_NAME)["SecretString"]
        data = json.loads(raw)
        key = serialization.load_pem_private_key(data["privateKey"].encode("utf-8"), password=None)
        _cached_cfg = (data["keyId"], data["teamId"], key)
    return _cached_cfg


def _b64u(b):
    return base64.urlsafe_b64encode(b).rstrip(b"=").decode("ascii")


def _make_jwt():
    key_id, team_id, priv_key = _get_cfg()
    header = _b64u(json.dumps({"alg": "ES256", "kid": key_id, "typ": "JWT"}, separators=(",", ":")).encode())
    claims = _b64u(json.dumps({"iss": team_id, "iat": int(time.time())}, separators=(",", ":")).encode())
    signing_input = f"{header}.{claims}".encode("ascii")
    der_sig = priv_key.sign(signing_input, ec.ECDSA(hashes.SHA256()))
    r, s = utils.decode_dss_signature(der_sig)
    raw_sig = r.to_bytes(32, "big") + s.to_bytes(32, "big")
    return f"{header}.{claims}.{_b64u(raw_sig)}"


def _post(host, path, body):
    req = urllib.request.Request(
        f"https://{host}{path}",
        data=json.dumps(body).encode("utf-8"),
        headers={"Authorization": f"Bearer {_make_jwt()}", "Content-Type": "application/json"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=8) as r:
            return r.status, r.read().decode("utf-8", errors="replace")
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", errors="replace")


def check_trial_used(device_token):
    token = str(device_token or "").strip()
    if not token:
        return False, ""
    payload = {
        "device_token": token,
        "transaction_id": str(uuid.uuid4()),
        "timestamp": int(time.time() * 1000),
    }
    for host in (PROD_HOST, SANDBOX_HOST):
        try:
            code, text = _post(host, "/v1/query_two_bits", payload)
        except Exception as exc:
            print(json.dumps({"message": "DeviceCheck query error", "host": host, "error": str(exc)[:200]}))
            continue
        if code == 200:
            if "Failed to find bit state" in text or not text.strip():
                return False, host
            try:
                data = json.loads(text)
                return bool(data.get("bit0")), host
            except Exception:
                return False, host
        if code == 400:
            continue
        print(json.dumps({"message": "DeviceCheck query non-200", "host": host, "status": code, "body": text[:200]}))
        break
    return False, ""


def mark_trial_used(device_token, host=""):
    token = str(device_token or "").strip()
    if not token:
        return False
    payload = {
        "device_token": token,
        "transaction_id": str(uuid.uuid4()),
        "timestamp": int(time.time() * 1000),
        "bit0": True,
        "bit1": False,
    }
    hosts = [host] if host in (PROD_HOST, SANDBOX_HOST) else [PROD_HOST, SANDBOX_HOST]
    for h in hosts:
        try:
            code, text = _post(h, "/v1/update_two_bits", payload)
            if code == 200:
                return True
            if code != 400:
                print(json.dumps({"message": "DeviceCheck update non-200", "host": h, "status": code, "body": text[:200]}))
                return False
        except Exception as exc:
            print(json.dumps({"message": "DeviceCheck update error", "host": h, "error": str(exc)[:200]}))
    return False
