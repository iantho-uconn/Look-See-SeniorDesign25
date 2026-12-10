import hashlib
import os
import time
import boto3

REGION = os.environ.get("AWS_REGION", "us-east-1")
TRIAL_LEDGER_TABLE = os.environ.get("TRIAL_LEDGER_TABLE", "LookSeeTrialLedger")
TRIAL_LEDGER_SALT = os.environ.get("TRIAL_LEDGER_SALT", "")

_table = boto3.resource("dynamodb", region_name=REGION).Table(TRIAL_LEDGER_TABLE)


def canonical_email(email):
    e = (email or "").strip().lower()
    if "@" not in e:
        return e
    local, domain = e.rsplit("@", 1)
    if domain in ("gmail.com", "googlemail.com"):
        domain = "gmail.com"
        local = local.split("+", 1)[0].replace(".", "")
    else:
        local = local.split("+", 1)[0]
    return f"{local}@{domain}"


def ledger_hash(value):
    return hashlib.sha256(f"{TRIAL_LEDGER_SALT}:{value}".encode("utf-8")).hexdigest()


def _exists(pk):
    if not TRIAL_LEDGER_SALT:
        return False
    return bool(_table.get_item(Key={"pk": pk}, ConsistentRead=True).get("Item"))


def is_email_used(email):
    norm = canonical_email(email)
    if not norm or "@" not in norm:
        return False
    return _exists(f"EMAIL#{ledger_hash(norm)}")


def any_email_used(emails):
    return any(is_email_used(e) for e in emails if e)


def is_card_used(fingerprint):
    fp = str(fingerprint or "").strip()
    if not fp:
        return False
    return _exists(f"CARD#{ledger_hash(fp)}")


def record_trial_usage(emails=(), card_fingerprints=(), source="billing"):
    if not TRIAL_LEDGER_SALT:
        return
    now = int(time.time())
    for raw_email in emails:
        norm = canonical_email(raw_email)
        if not norm or "@" not in norm:
            continue
        _table.put_item(Item={
            "pk": f"EMAIL#{ledger_hash(norm)}",
            "kind": "email",
            "recordedAt": now,
            "source": source,
        })
    for fp in card_fingerprints:
        fp_clean = str(fp or "").strip()
        if not fp_clean:
            continue
        _table.put_item(Item={
            "pk": f"CARD#{ledger_hash(fp_clean)}",
            "kind": "card",
            "recordedAt": now,
            "source": source,
        })
