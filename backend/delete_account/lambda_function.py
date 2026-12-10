import hashlib
import json
import logging
import os
import time

import boto3
import stripe
from boto3.dynamodb.conditions import Key
from botocore.exceptions import ClientError

from deletion_protocol import DeletionProtocol, REGION

log = logging.getLogger(__name__)
log.setLevel(logging.INFO)

stripe.api_key = os.environ.get("STRIPE_SECRET_KEY", "")
COGNITO_USER_POOL_ID = os.environ.get("COGNITO_USER_POOL_ID", "us-east-1_jtRQYiVAa")
DELETE_WORKER_LAMBDA_NAME = os.environ.get("DELETE_WORKER_LAMBDA_NAME", "LookSee-DeleteLandmarkWorker")
TRIAL_LEDGER_TABLE = os.environ.get("TRIAL_LEDGER_TABLE", "LookSeeTrialLedger")
TRIAL_LEDGER_SALT = os.environ.get("TRIAL_LEDGER_SALT", "")
USERS_TABLE = os.environ.get("USERS_TABLE_NAME", "LookSeeUsers")
BILLING_TABLE = os.environ.get("BILLING_TABLE_NAME", "LookSeeBillingState")
SCAN_HISTORY_TABLE = os.environ.get("SCAN_HISTORY_TABLE", "LookSeeScanHistory")
USERNAMES_TABLE = os.environ.get("USERNAMES_TABLE_NAME", "LookSeeUsernames")
PROMOTIONS_TABLE = os.environ.get("PROMOTIONS_TABLE", "LookSeePromotions")
LANDMARKS_TABLE = os.environ.get("LANDMARKS_TABLE", "LookSeeLandmarks")

ddb = boto3.resource("dynamodb", region_name=REGION)
lambda_client = boto3.client("lambda", region_name=REGION)
sns_client = boto3.client("sns", region_name=REGION)
cognito = boto3.client("cognito-idp", region_name=REGION)
protocol = DeletionProtocol()


def resp(code, body):
    return {
        "statusCode": code,
        "headers": {
            "Content-Type": "application/json",
            "Access-Control-Allow-Origin": "*",
            "Access-Control-Allow-Headers": "Content-Type,Authorization",
            "Access-Control-Allow-Methods": "OPTIONS,POST,DELETE",
        },
        "body": json.dumps(body),
    }


def get_claims(event):
    auth = event.get("requestContext", {}).get("authorizer", {}) or {}
    claims = (auth.get("jwt") or {}).get("claims")
    return claims if isinstance(claims, dict) else (auth.get("claims") or {})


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


def record_trial_ledger(emails, card_fingerprints):
    if not TRIAL_LEDGER_SALT:
        return
    tbl = ddb.Table(TRIAL_LEDGER_TABLE)
    now = int(time.time())
    for raw_email in emails:
        norm = canonical_email(raw_email)
        if not norm or "@" not in norm:
            continue
        tbl.put_item(Item={
            "pk": f"EMAIL#{ledger_hash(norm)}",
            "kind": "email",
            "recordedAt": now,
            "source": "delete_account",
        })
    for fp in card_fingerprints:
        fp_clean = str(fp or "").strip()
        if not fp_clean:
            continue
        tbl.put_item(Item={
            "pk": f"CARD#{ledger_hash(fp_clean)}",
            "kind": "card",
            "recordedAt": now,
            "source": "delete_account",
        })


def query_all(table, **kwargs):
    items = []
    while True:
        res = table.query(**kwargs)
        items.extend(res.get("Items", []))
        last = res.get("LastEvaluatedKey")
        if not last:
            break
        kwargs["ExclusiveStartKey"] = last
    return items


def handle_stripe_and_trial_audit(uid, user_item, billing_items, emails):
    customer_id = str((user_item or {}).get("stripeCustomerId") or "").strip()
    had_trial = bool(
        (user_item or {}).get("trialUsed")
        or (user_item or {}).get("isFreeTrial")
        or (user_item or {}).get("trialReservedBy")
    )
    sub_ids = set()
    for item in billing_items:
        if item.get("isTrial") or item.get("trial"):
            had_trial = True
        src = str(item.get("sourceId") or "")
        if src.startswith("sub_"):
            sub_ids.add(src)
        if item.get("record_id", "").startswith("ENT#"):
            had_trial = True

    card_fps = set()
    canceled_subs = []

    def _as_dict(obj):
        if obj is None:
            return {}
        if isinstance(obj, dict):
            return obj
        if hasattr(obj, "to_dict_recursive"):
            return obj.to_dict_recursive()
        if hasattr(obj, "to_dict"):
            return obj.to_dict()
        return dict(obj)

    if stripe.api_key and customer_id:
        try:
            cust = _as_dict(stripe.Customer.retrieve(customer_id))
            if cust and not cust.get("deleted") and cust.get("email"):
                emails.add(cust["email"])
        except Exception as exc:
            log.warning("Stripe customer retrieve failed for %s: %s", customer_id, exc)

        try:
            pms = _as_dict(stripe.PaymentMethod.list(customer=customer_id, type="card", limit=25))
            for pm in pms.get("data", []):
                pm_d = _as_dict(pm)
                fp = (_as_dict(pm_d.get("card"))).get("fingerprint")
                if fp:
                    card_fps.add(fp)
        except Exception as exc:
            log.warning("Stripe payment method list failed for %s: %s", customer_id, exc)

        try:
            subs = _as_dict(stripe.Subscription.list(customer=customer_id, status="all", limit=25))
            for sub in subs.get("data", []):
                sub_d = _as_dict(sub)
                sid = sub_d.get("id")
                if sid:
                    sub_ids.add(sid)
                if sub_d.get("trial_end") or sub_d.get("status") == "trialing":
                    had_trial = True
                dpm = sub_d.get("default_payment_method")
                if isinstance(dpm, str) and dpm.startswith("pm_"):
                    try:
                        pm_d = _as_dict(stripe.PaymentMethod.retrieve(dpm))
                        fp = (_as_dict(pm_d.get("card"))).get("fingerprint")
                        if fp:
                            card_fps.add(fp)
                    except Exception:
                        pass
                if sid and sub_d.get("status") not in ("canceled", "incomplete_expired"):
                    try:
                        stripe.Subscription.cancel(sid)
                        canceled_subs.append(sid)
                    except Exception as exc:
                        log.warning("Stripe cancel failed for %s: %s", sid, exc)
        except Exception as exc:
            log.warning("Stripe subscription list failed for %s: %s", customer_id, exc)

    for sid in sub_ids:
        if sid in canceled_subs or not stripe.api_key:
            continue
        try:
            sub_d = _as_dict(stripe.Subscription.retrieve(sid))
            if sub_d.get("trial_end") or sub_d.get("status") == "trialing":
                had_trial = True
            if sub_d.get("status") not in ("canceled", "incomplete_expired"):
                stripe.Subscription.cancel(sid)
                canceled_subs.append(sid)
        except Exception as exc:
            log.warning("Stripe direct sub cancel failed for %s: %s", sid, exc)

    if had_trial:
        record_trial_ledger(emails, card_fps)

    return had_trial, canceled_subs


def delete_owned_landmarks(uid, email):
    landmarks_tbl = ddb.Table(LANDMARKS_TABLE)
    owned = query_all(
        landmarks_tbl,
        IndexName="ownerUserId-index",
        KeyConditionExpression=Key("ownerUserId").eq(uid),
    )
    seen_ids = set()
    queued = []
    for lm in owned:
        lid = lm.get("landmarkId")
        if not lid or lid in seen_ids:
            continue
        seen_ids.add(lid)
        status = str(lm.get("status") or "").upper()
        del_status = str(lm.get("deletionStatus") or "").upper()
        if status == "DELETED" or del_status == "DELETED":
            continue
        try:
            marker = protocol.request(lm, uid, email)
        except ValueError:
            landmarks_tbl.delete_item(Key={"landmarkId": lid})
            queued.append(lid)
            continue
        except ClientError as exc:
            if exc.response.get("Error", {}).get("Code") == "TransactionCanceledException":
                marker = protocol.marker(lid)
            else:
                raise

        if not marker or marker.get("cleanupStatus") != "SCOPED_CLEANUP_COMPLETE":
            lambda_client.invoke(
                FunctionName=DELETE_WORKER_LAMBDA_NAME,
                InvocationType="Event",
                Payload=json.dumps({"landmarkId": lid, "requestedBy": uid}).encode("utf-8"),
            )
        queued.append(lid)
    return queued


def cleanup_user_records(uid, user_item, billing_items, emails):
    if user_item and user_item.get("pushEndpointArn"):
        try:
            sns_client.delete_endpoint(EndpointArn=user_item["pushEndpointArn"])
        except Exception as exc:
            log.warning("SNS delete_endpoint failed: %s", exc)

    history_tbl = ddb.Table(SCAN_HISTORY_TABLE)
    hist_items = query_all(history_tbl, KeyConditionExpression=Key("userId").eq(uid))
    if hist_items:
        with history_tbl.batch_writer() as batch:
            for item in hist_items:
                batch.delete_item(Key={"userId": item["userId"], "scannedAt": item["scannedAt"]})

    billing_tbl = ddb.Table(BILLING_TABLE)
    if billing_items:
        with billing_tbl.batch_writer() as batch:
            for item in billing_items:
                batch.delete_item(Key={"user_id": item["user_id"], "record_id": item["record_id"]})

    promo_tbl = ddb.Table(PROMOTIONS_TABLE)
    for em in emails:
        em_clean = (em or "").strip().lower()
        if not em_clean:
            continue
        promos = query_all(promo_tbl, KeyConditionExpression=Key("userEmail").eq(em_clean))
        if promos:
            with promo_tbl.batch_writer() as batch:
                for p in promos:
                    owner = p.get("ownerUserId") or p.get("userId")
                    if owner and owner != uid:
                        continue
                    batch.delete_item(Key={"userEmail": p["userEmail"], "promotionId": p["promotionId"]})

    if user_item and user_item.get("username"):
        uname_tbl = ddb.Table(USERNAMES_TABLE)
        for candidate in {user_item["username"], user_item["username"].lower()}:
            existing = uname_tbl.get_item(Key={"username": candidate}).get("Item")
            if existing:
                owner = existing.get("user_id") or existing.get("userId")
                if not owner or owner == uid:
                    uname_tbl.delete_item(Key={"username": candidate})

    ddb.Table(USERS_TABLE).delete_item(Key={"user_id": uid})


def delete_cognito_user(uid, claims):
    username = claims.get("cognito:username") or claims.get("username")
    if username:
        try:
            cognito.admin_delete_user(UserPoolId=COGNITO_USER_POOL_ID, Username=username)
            return True
        except cognito.exceptions.UserNotFoundException:
            pass
    res = cognito.list_users(UserPoolId=COGNITO_USER_POOL_ID, Filter=f'sub = "{uid}"', Limit=1)
    users = res.get("Users", [])
    if users:
        cognito.admin_delete_user(UserPoolId=COGNITO_USER_POOL_ID, Username=users[0]["Username"])
        return True
    return False


def lambda_handler(event, context):
    method = (
        event.get("requestContext", {}).get("http", {}).get("method")
        or event.get("httpMethod")
        or ""
    ).upper()
    if method == "OPTIONS":
        return resp(200, {"ok": True})
    if method not in ("POST", "DELETE"):
        return resp(405, {"error": "Method not allowed"})

    claims = get_claims(event)
    uid = str(claims.get("sub") or "").strip()
    if not uid:
        return resp(401, {"error": "Unauthorized"})

    email = str(claims.get("email") or "").strip().lower()
    emails = {email} if email else set()

    try:
        user_item = ddb.Table(USERS_TABLE).get_item(Key={"user_id": uid}).get("Item") or {}
        for key in ("email", "previousEmail", "userEmail"):
            if user_item.get(key):
                emails.add(str(user_item[key]).strip().lower())

        billing_items = query_all(
            ddb.Table(BILLING_TABLE),
            KeyConditionExpression=Key("user_id").eq(uid),
        )

        had_trial, canceled_subs = handle_stripe_and_trial_audit(uid, user_item, billing_items, emails)
        queued_landmarks = delete_owned_landmarks(uid, email)
        cleanup_user_records(uid, user_item, billing_items, emails)
        cognito_deleted = delete_cognito_user(uid, claims)

        log.info(
            "Deleted account uid=%s landmarks=%d canceled_subs=%d had_trial=%s cognito_deleted=%s",
            uid, len(queued_landmarks), len(canceled_subs), had_trial, cognito_deleted,
        )
        return resp(200, {
            "ok": True,
            "landmarksQueuedForDeletion": len(queued_landmarks),
            "subscriptionsCanceled": len(canceled_subs),
            "cognitoDeleted": cognito_deleted,
        })
    except Exception:
        log.exception("Account deletion failed for uid=%s", uid)
        return resp(500, {"error": "Account deletion failed. Please try again."})
