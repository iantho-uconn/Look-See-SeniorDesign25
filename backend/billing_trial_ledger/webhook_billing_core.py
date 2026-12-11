"""Shared by checkout, webhook and lifecycle Lambdas. Python 3.12.

No landmark writes or email sends occur in this foundation release.
"""
import calendar
import json
import os
import time
import uuid
from contextlib import contextmanager
from datetime import datetime, timezone
from decimal import Decimal

import boto3
import stripe
import trial_ledger
import device_check
from boto3.dynamodb.conditions import Key
from boto3.dynamodb.types import TypeSerializer
from botocore.exceptions import ClientError

USERS_NAME = os.environ.get("USERS_TABLE_NAME", "LookSeeUsers")
BILLING_NAME = os.environ.get("BILLING_TABLE_NAME", "LookSeeBillingState")
POOL = os.environ.get("COGNITO_USER_POOL_ID", "")
BUSINESS_GROUP = os.environ.get("BUSINESS_GROUP", "business-users")
BASE_GROUP = os.environ.get("AUTHENTICATED_GROUP", "authenticated-users")
stripe.api_key = os.environ.get("STRIPE_SECRET_KEY", "")
# Explicit pin preserves payment_intent/subscription invoice fields used below.
stripe.api_version = "2023-10-16"
stripe.max_network_retries = 1
db = boto3.resource("dynamodb")
ddb_client = boto3.client("dynamodb")
users = db.Table(USERS_NAME)
billing = db.Table(BILLING_NAME)
cognito = boto3.client("cognito-idp")
serializer = TypeSerializer()
DAY = 86400
PLANS = {1: (1000, 10), 3: (2500, 25), 5: (3500, 35)}
PACKS = {1: 300, 5: 1000, 10: 1500, 25: 3500, 50: 6000, 100: 10000}
NOTICE_DAYS = (0, 7, 14, 15, 21, 28)


class APIError(Exception):
    def __init__(self, status, message):
        self.status, self.message = status, message
        super().__init__(message)


def now():
    return int(time.time())


def integer(value, default=0):
    try:
        return int(value)
    except (ValueError, TypeError):
        return default


def object_id(value):
    return value if isinstance(value, str) else (value or {}).get("id", "")


def result(status, body):
    return {"statusCode": status, "headers": {"Content-Type": "application/json"},
            "body": json.dumps(body, default=lambda v: int(v) if isinstance(v, Decimal) else str(v))}


def get_user(uid):
    return users.get_item(Key={"user_id": uid}, ConsistentRead=True).get("Item", {})


def get_record(uid, record):
    return billing.get_item(Key={"user_id": uid, "record_id": record}, ConsistentRead=True).get("Item", {})


def records(uid, prefix):
    args = {"KeyConditionExpression": Key("user_id").eq(uid) & Key("record_id").begins_with(prefix),
            "ConsistentRead": True}
    while True:
        page = billing.query(**args)
        yield from page.get("Items", [])
        if not page.get("LastEvaluatedKey"):
            break
        args["ExclusiveStartKey"] = page["LastEvaluatedKey"]


def encode(value):
    return {k: serializer.serialize(v) for k, v in value.items()}


@contextmanager
def user_lock(uid, context):
    # Configure each Lambda timeout <=60s; lease is deliberately longer.
    if context and context.get_remaining_time_in_millis() > 65000:
        raise RuntimeError("Set this Lambda timeout to 60 seconds or less")
    token = str(uuid.uuid4())
    try:
        billing.put_item(Item={"user_id": uid, "record_id": "LOCK", "owner": token, "leaseUntil": now() + 120},
                         ConditionExpression="attribute_not_exists(record_id) OR leaseUntil < :n",
                         ExpressionAttributeValues={":n": now()})
    except ClientError as e:
        if e.response["Error"]["Code"] == "ConditionalCheckFailedException":
            raise APIError(409, "Billing update in progress. Please retry shortly.") from e
        raise
    try:
        yield token
    finally:
        try:
            billing.delete_item(Key={"user_id": uid, "record_id": "LOCK"},
                                ConditionExpression="#o = :o", ExpressionAttributeNames={"#o": "owner"},
                                ExpressionAttributeValues={":o": token})
        except ClientError as e:
            if e.response["Error"]["Code"] != "ConditionalCheckFailedException":
                raise


def transaction(uid, token, actions):
    guard = {"ConditionCheck": {"TableName": BILLING_NAME,
             "Key": encode({"user_id": uid, "record_id": "LOCK"}),
             "ConditionExpression": "#o = :o AND leaseUntil > :n",
             "ExpressionAttributeNames": {"#o": "owner"},
             "ExpressionAttributeValues": encode({":o": token, ":n": now() + 5})}}
    ddb_client.transact_write_items(TransactItems=[guard] + actions)


def save_record(uid, token, record):
    transaction(uid, token, [{"Put": {"TableName": BILLING_NAME, "Item": encode({**record, "user_id": uid})}}])


def update_user(uid, token, fields):
    fields = {**fields, "updated_at": datetime.now(timezone.utc).isoformat()}
    names = {f"#k{i}": key for i, key in enumerate(fields)}
    vals = {f":v{i}": value for i, value in enumerate(fields.values())}
    expression = "SET " + ", ".join(f"#k{i} = :v{i}" for i in range(len(fields)))
    transaction(uid, token, [{"Update": {"TableName": USERS_NAME, "Key": encode({"user_id": uid}),
                    "UpdateExpression": expression, "ExpressionAttributeNames": names,
                    "ExpressionAttributeValues": encode(vals)}}])



# Wallet rollout is deliberately opt-in until all readers/writers are deployed.
from token_wallet import (enabled as wallet_enabled, number as wallet_number,
                          fields as wallet_fields, live_lots, add as wallet_add,
                          update_action as wallet_update)


def wallet_access_fields(uid):
    entitlements = list(records(uid, "ENT#"))
    return {"tokenPaidUntil": max((integer(e.get("paidUntil")) for e in entitlements), default=0),
            "tokenTrialUntil": max((integer(e.get("accessUntil")) for e in entitlements
                                    if e.get("isTrial")), default=0)}


def ensure_wallet(uid, token):
    user = get_user(uid)
    if wallet_enabled(user):
        return user
    rollout = get_record("__TOKEN_WALLET__", "ROLLOUT")
    if not rollout.get("newWalletsEnabled") or not user or wallet_number(user.get("tokenBalance", 0)) != 0:
        return user
    fields = {**wallet_access_fields(uid), **wallet_fields(user, {}, now())}
    transaction(uid, token, [wallet_update(USERS_NAME, user, fields)])
    return get_user(uid)


def order_allocations(order, source, expiry):
    if order["kind"] == "token_pack":
        return [("purchased", integer(order["tokens"]), 0, source)]
    base = 10 if order.get("trial") else PLANS[integer(order["years"])][1]
    addon = 0 if order.get("trial") else integer(order["tokens"]) - base
    if addon < 0 or (addon and PACKS.get(addon) != integer(order.get("addonCents"))):
        raise RuntimeError("Token allocation does not match the verified catalog")
    return [("subscription", base, expiry, source), ("purchased", addon, 0, source)]

def grant_once(uid, token, key, count, legacy_event_id="", allocations=None):
    record_id = "GRANT#" + key
    if get_record(uid, record_id):
        return
    user = ensure_wallet(uid, token)
    if legacy_event_id and legacy_event_id in user.get("processedStripeEventIds", set()):
        count = 0
        allocations = []
    if allocations is None or sum(wallet_number(a[1]) for a in allocations) != count:
        raise RuntimeError("Verified token allocations are required")
    audit = {"user_id": uid, "record_id": record_id, "tokens": count, "appliedAt": now(),
             "allocations": [{"kind": k, "tokens": n, "expiresAt": e, "sourceId": s}
                             for k, n, e, s in allocations]}
    actions = [{"Put": {"TableName": BILLING_NAME, "Item": encode(audit),
                        "ConditionExpression": "attribute_not_exists(record_id)"}}]
    if wallet_enabled(user):
        access_fields = wallet_access_fields(uid)
        effective = {**user, **access_fields}
        values = {**access_fields, **wallet_add(effective, key, allocations, now())}
        actions.append(wallet_update(USERS_NAME, user, values))
    elif count > 0:
        # Legacy balances stay intact until a reviewed allocation is supplied.
        # Migration and this grant cannot race: migration sets wallet version.
        actions.append({"Update": {"TableName": USERS_NAME, "Key": encode({"user_id": uid}),
            "UpdateExpression": "SET tokenWalletReviewRequired = :yes ADD tokenBalance :n",
            "ConditionExpression": "attribute_exists(user_id) AND attribute_not_exists(tokenWalletVersion)",
            "ExpressionAttributeValues": encode({":n": count, ":yes": True})}})
    transaction(uid, token, actions)


def add_years(epoch, years):
    dt = datetime.fromtimestamp(epoch, timezone.utc)
    year = dt.year + years
    return int(dt.replace(year=year, day=min(dt.day, calendar.monthrange(year, dt.month)[1])).timestamp())


def validate_purchase(body):
    """Accept existing iOS fields but calculate every price/reward server-side."""
    kind = body.get("purchaseType", "yearly_subscription")
    if kind == "token_pack":
        count = integer(body.get("tokenCount"), -1)
        amount = PACKS.get(count)
        if amount is None or integer(body.get("amountCents"), -1) != amount:
            raise APIError(400, "Invalid token pack")
        return {"kind": kind, "years": 0, "planCents": 0, "amount": amount, "tokens": count, "trial": False}
    if kind != "yearly_subscription":
        raise APIError(400, "Unsupported purchase type")
    years = integer(body.get("planYears"), -1)
    if years not in PLANS:
        raise APIError(400, "Invalid plan duration")
    price, base = PLANS[years]
    if integer(body.get("planCents"), -1) != price:
        raise APIError(400, "Invalid plan price")
    trial = body.get("isFreeTrial", False)
    if not isinstance(trial, bool):
        raise APIError(400, "Invalid trial flag")
    addon = integer(body.get("addOnCents", 0), -1)
    tokens = integer(body.get("tokenCount"), -1)
    if trial:
        if (years, addon, tokens) != (1, 0, 2):
            raise APIError(400, "Invalid trial selection")
    elif (tokens - base, addon) not in [(0, 0)] + list(PACKS.items()):
        raise APIError(400, "Invalid token add-on")
    return {"kind": kind, "years": years, "planCents": price, "amount": price + addon,
            "tokens": tokens, "trial": trial, "addonCents": addon}


def lifecycle(expiry, current_time):
    if not expiry:
        return "NONE"
    if current_time < expiry:
        return "ACTIVE"
    if current_time < expiry + 15 * DAY:
        return "GRACE"
    if current_time < expiry + 30 * DAY:
        return "EXCLUSION_DUE"
    return "DELETION_DUE"


def aggregate(entitlements, current_time):
    qualified = [e for e in entitlements if integer(e.get("accessUntil")) > 0]
    expiry = max((integer(e["accessUntil"]) for e in qualified), default=0)
    live = [e for e in qualified if integer(e["accessUntil"]) > current_time]
    selected = max(live or qualified, key=lambda e: integer(e.get("activatedAt")), default={})
    return expiry, selected, lifecycle(expiry, current_time)


def invoice_subscription(invoice):
    return object_id(invoice.get("subscription")) or object_id(
        (invoice.get("parent") or {}).get("subscription_details", {}).get("subscription"))


def subscription_paid_until(sub_id):
    # The most recently created paid invoice is sufficient for these fixed-price,
    # single-item plans. Stored accessUntil never decreases on an older payment.
    invoices = stripe.Invoice.list(subscription=sub_id, status="paid", limit=1)
    data = invoices.get("data", [])
    if not data:
        return 0, None
    invoice = data[0]
    period_end = 0
    for line in stripe.Invoice.list_lines(invoice["id"], limit=100).auto_paging_iter():
        parent = line.get("parent") or {}
        recurring = line.get("type") == "subscription" or parent.get("type") == "subscription_item_details"
        if recurring and not line.get("proration", False):
            period_end = max(period_end, integer((line.get("period") or {}).get("end")))
    return period_end, invoice


def owned_order(uid, metadata):
    oid = metadata.get("order_id", "")
    return get_record(uid, "ORDER#" + oid) if oid else {}


def sync_subscription(uid, token, sub_id):
    sub = stripe.Subscription.retrieve(sub_id)
    metadata = sub.get("metadata") or {}
    if metadata.get("user_id") != uid:
        raise RuntimeError("Subscription ownership mismatch")
    existing = get_record(uid, "ENT#" + sub_id)
    order = owned_order(uid, metadata)
    user = get_user(uid)
    if not existing and not order and user.get("stripeSubscriptionId") != sub_id:
        raise RuntimeError("Unregistered subscription: manual reconciliation required")
    paid_until, invoice = subscription_paid_until(sub_id)
    trial_end = integer(sub.get("trial_end"))
    # A zero-value trial invoice does not establish paid access.
    if invoice and integer(invoice.get("amount_paid")) == 0 and paid_until <= trial_end:
        paid_until = 0
    trial_verified = bool(order.get("setupVerified")) if order else bool(
        user.get("stripeSubscriptionId") == sub_id and user.get("tier") == "business")
    access = max(integer(existing.get("accessUntil")), paid_until)
    if trial_end and trial_verified:
        access = max(access, trial_end)
    items = (sub.get("items") or {}).get("data", [])
    price = (items[0].get("price") or {}) if items else {}
    years = integer((price.get("recurring") or {}).get("interval_count"), 1)
    cents = integer(price.get("unit_amount"))
    ent = {"record_id": "ENT#" + sub_id, "sourceId": sub_id, "kind": "recurring",
           "accessUntil": access, "paidUntil": max(paid_until, integer(existing.get("paidUntil"))),
           "status": sub.get("status", "unknown"), "cancelAtPeriodEnd": bool(sub.get("cancel_at_period_end")),
           "years": years, "planCents": cents, "activatedAt": integer(sub.get("created")),
           "isTrial": sub.get("status") == "trialing", "checkedAt": now()}
    save_record(uid, token, ent)
    if order:
        if sub.get("status") == "trialing" and trial_verified:
            grant_once(uid, token, "trial:" + sub_id, 2, allocations=[("trial", 2, trial_end, sub_id)])
            update_user(uid, token, {"trialUsed": True})
            order["status"] = "CONFIRMED"
        elif paid_until > 0:
            reward = 10 if order.get("trial") else integer(order.get("tokens"))
            grant_once(uid, token, "initial-paid:" + sub_id, reward, allocations=order_allocations(order, sub_id, paid_until))
            order["status"] = "CONFIRMED"
        if order.get("status") == "CONFIRMED":
            # Finish a purchased upgrade before disabling renewal of old plans.
            retire_old_subscriptions(uid, token, order, sub_id)
        save_record(uid, token, order)
    sync_renewal_tokens(uid, token, sub)
    return ent


def retire_old_subscriptions(uid, token, order, keep_id):
    for old_id in order.get("replacesSubscriptions", []):
        if old_id == keep_id:
            continue
        old = stripe.Subscription.retrieve(old_id)
        if (old.get("metadata") or {}).get("user_id") != uid:
            raise RuntimeError("Replaced subscription ownership mismatch")
        # Preserve the previously recorded paid-through entitlement. Cancel the
        # old recurring contract only AFTER the replacement purchase succeeded.
        if old.get("status") not in {"canceled", "incomplete_expired"}:
            stripe.Subscription.delete(old_id, prorate=False, invoice_now=False)
    order["retirementComplete"] = True



def verified_payment_subscription(uid, pi, order):
    """Classify using Stripe invoice linkage, never purchase_type alone."""
    invoice_ref = pi.get("invoice")
    if invoice_ref:
        invoice_id = object_id(invoice_ref)
        if not isinstance(invoice_id, str) or not invoice_id.startswith("in_"):
            raise RuntimeError("Invalid payment invoice binding")
        invoice = stripe.Invoice.retrieve(invoice_id)
        if invoice.get("id") != invoice_id:
            raise RuntimeError("Invoice ID mismatch")
        sub_id = invoice_subscription(invoice)
        if not sub_id:
            raise RuntimeError("Invoice payment requires billing review")
        if object_id(invoice.get("payment_intent")) != pi.get("id"):
            raise RuntimeError("Invoice payment binding mismatch")
        customer = object_id(pi.get("customer"))
        if not customer or object_id(invoice.get("customer")) != customer:
            raise RuntimeError("Invoice customer mismatch")
        if not order or order.get("kind") != "yearly_subscription":
            raise RuntimeError("Subscription invoice requires a registered order")
        if integer(order.get("years")) not in (1, 3):
            raise RuntimeError("Invoice does not match recurring plan")
        if order.get("sourceId") != sub_id:
            raise RuntimeError("Subscription order binding not established; retry")
        sub = stripe.Subscription.retrieve(sub_id)
        if sub.get("id") != sub_id or object_id(sub.get("customer")) != customer:
            raise RuntimeError("Subscription customer mismatch")
        metadata = sub.get("metadata") or {}
        if metadata.get("user_id") != uid or metadata.get("order_id") != order.get("orderId"):
            raise RuntimeError("Subscription ownership/order mismatch")
        return sub_id
    if order:
        if order.get("sourceId") != pi.get("id"):
            raise RuntimeError("Standalone payment order binding not established; retry")
        if order.get("kind") == "yearly_subscription":
            if integer(order.get("years")) != 5:
                raise RuntimeError("Recurring purchase missing invoice; review required")
        elif order.get("kind") != "token_pack":
            raise RuntimeError("Unsupported standalone payment")
    return None

def sync_payment(uid, token, pi_id, event_created, event_id):
    pi = stripe.PaymentIntent.retrieve(pi_id)
    metadata = pi.get("metadata") or {}
    if metadata.get("user_id") != uid or pi.get("status") != "succeeded":
        raise RuntimeError("Payment ownership/status mismatch")
    order = owned_order(uid, metadata)
    recurring_id = verified_payment_subscription(uid, pi, order)
    if recurring_id:
        sync_subscription(uid, token, recurring_id)
        return
    kind = metadata.get("purchase_type")
    if not order:
        if kind == "token_pack":
            # Transition support for in-flight purchases created by old checkout.
            count = integer(metadata.get("tokens_bought"))
            if PACKS.get(count) != integer(pi.get("amount_received")) or pi.get("currency") != "usd":
                raise RuntimeError("Legacy payment does not match catalog")
            grant_once(uid, token, "payment:" + pi_id, count, event_id, allocations=[("purchased", count, 0, pi_id)])
            return
        raise RuntimeError("Legacy fixed-pass payment requires manual reconciliation; no access modified")
    if integer(pi.get("amount_received")) != integer(order["amount"]) or pi.get("currency") != "usd":
        raise RuntimeError("Payment amount does not match order")
    if order["kind"] == "yearly_subscription":
        existing = get_record(uid, "ENT#" + pi_id)
        if not existing:
            # Immutable timestamp from Stripe's success event; retries cannot extend it.
            expiry = add_years(event_created, integer(order["years"]))
            save_record(uid, token, {"record_id": "ENT#" + pi_id, "sourceId": pi_id, "kind": "fixed",
                        "accessUntil": expiry, "paidUntil": expiry, "activatedAt": event_created,
                        "years": integer(order["years"]), "planCents": integer(order["planCents"]),
                        "status": "paid", "isTrial": False})
        retire_old_subscriptions(uid, token, order, "")
    grant_once(uid, token, "payment:" + pi_id, integer(order["tokens"]),
               allocations=order_allocations(order, pi_id, integer(get_record(uid, "ENT#" + pi_id).get("paidUntil"))))
    order["status"] = "CONFIRMED"
    save_record(uid, token, order)


def sync_setup(uid, token, setup_id):
    setup = stripe.SetupIntent.retrieve(setup_id)
    md = setup.get("metadata") or {}
    order = owned_order(uid, md)
    if md.get("user_id") != uid or not order or setup.get("status") != "succeeded":
        raise RuntimeError("Unregistered or unverified trial setup")
    sub_id = md.get("subscription_id")
    sub = stripe.Subscription.retrieve(sub_id)
    if (sub.get("metadata") or {}).get("user_id") != uid or object_id(sub.get("customer")) != object_id(setup.get("customer")):
        raise RuntimeError("Trial setup ownership mismatch")
    if sub.get("status") != "trialing":
        return
    pm_id = object_id(setup.get("payment_method"))
    card_fp = ""
    if pm_id:
        try:
            pm = stripe.PaymentMethod.retrieve(pm_id)
            card_fp = (pm.get("card") or {}).get("fingerprint") or ""
        except Exception as exc:
            print(json.dumps({"message": "PaymentMethod fingerprint lookup failed", "error": str(exc)[:200]}))
    user = get_user(uid)
    emails = {user.get("email", ""), user.get("previousEmail", ""), user.get("userEmail", "")}
    cust_id = object_id(setup.get("customer"))
    if cust_id:
        try:
            cust = stripe.Customer.retrieve(cust_id)
            if cust and not cust.get("deleted") and cust.get("email"):
                emails.add(cust["email"])
        except Exception:
            pass
    if trial_ledger.is_card_used(card_fp) or trial_ledger.any_email_used(emails):
        try:
            stripe.Subscription.cancel(sub_id)
        except Exception as exc:
            print(json.dumps({"message": "Failed to cancel rejected trial sub", "subId": sub_id, "error": str(exc)[:200]}))
        order["status"] = "REJECTED_TRIAL"
        order["rejectionReason"] = "This card or email has already been used for a LookSee free trial."
        save_record(uid, token, order)
        update_user(uid, token, {"trialUsed": True, "billingPendingOrderId": "", "trialReservedBy": ""})
        return
    stripe.Subscription.modify(sub_id, default_payment_method=pm_id)
    order["setupVerified"] = True
    save_record(uid, token, order)
    sync_subscription(uid, token, sub_id)
    trial_ledger.record_trial_usage(emails=emails, card_fingerprints=[card_fp] if card_fp else [], source="trial_setup")
    if order.get("deviceCheckToken"):
        device_check.mark_trial_used(order["deviceCheckToken"], host=order.get("deviceCheckHost", ""))


def reconcile(uid, token, refresh=True):
    user = get_user(uid)
    legacy_id = user.get("stripeSubscriptionId", "")
    known = list(records(uid, "ENT#"))
    if legacy_id and not any(e.get("sourceId") == legacy_id for e in known):
        sync_subscription(uid, token, legacy_id)
        known = list(records(uid, "ENT#"))
    if refresh:
        for ent in known:
            if ent["kind"] == "recurring":
                sync_subscription(uid, token, ent["sourceId"])
    # Unknown legacy fixed plans require a reviewed migration, not guessed dates.
    if not known and not legacy_id and integer(user.get("subscriptionExpiresAt")):
        update_user(uid, token, {"billingReviewRequired": True, "billingReviewReason": "Legacy fixed plan needs verified purchase migration"})
        return get_user(uid)
    expiry, selected, state = aggregate(list(records(uid, "ENT#")), now())
    cycle = f"{uid}:{expiry}" if expiry and expiry <= now() else ""
    fields = {"billingLifecycleStatus": state, "billingReviewRequired": False,
              "billingAccessUntil": expiry, "subscriptionExpiresAt": expiry,
              "billingExpirationCycleId": cycle, "subscriptionExpiredAt": expiry if cycle else 0,
              "excludeFromTrainingAt": expiry + 15 * DAY if expiry else 0,
              "deletionEligibleAt": expiry + 30 * DAY if expiry else 0,
              "billingNextCheckAt": min(expiry, now() + 3600) if expiry > now() else now() + 3600,
              "billingReconciledAt": now(), "billingVersion": 2,
              "tier": "business" if state == "ACTIVE" else "authenticated",
              "activePlanCents": integer(selected.get("planCents")),
              "activePlanYears": integer(selected.get("years")),
              "isFreeTrial": bool(selected.get("isTrial")) if state == "ACTIVE" else False,
              "subscriptionCancelAtPeriodEnd": bool(selected.get("cancelAtPeriodEnd")),
              "stripeSubscriptionId": selected.get("sourceId", "") if selected.get("kind") == "recurring" else ""}
    if user.get("billingExpirationCycleId") and not cycle:
        fields["billingRestorationRequired"] = user.get("billingLifecycleStatus") in {"EXCLUSION_DUE", "DELETION_DUE"}
    user = ensure_wallet(uid, token)
    if wallet_enabled(user):
        fields.update(wallet_access_fields(uid))
        effective = {**user, **fields}
        fields.update(wallet_fields(user, live_lots(effective, now()), now()))
        fields["tokenWalletReviewRequired"] = False
        transaction(uid, token, [wallet_update(USERS_NAME, user, fields)])
    else:
        fields["tokenWalletReviewRequired"] = True
        update_user(uid, token, fields)
    # Repeatable side effects: if Cognito fails, a Stripe retry/checker repairs it.
    if not POOL:
        raise RuntimeError("COGNITO_USER_POOL_ID is required")
    cognito.admin_add_user_to_group(UserPoolId=POOL, Username=uid, GroupName=BASE_GROUP)
    if state == "ACTIVE":
        cognito.admin_add_user_to_group(UserPoolId=POOL, Username=uid, GroupName=BUSINESS_GROUP)
    else:
        cognito.admin_remove_user_from_group(UserPoolId=POOL, Username=uid, GroupName=BUSINESS_GROUP)
    return get_user(uid)


def sync_renewal_tokens(uid, token, sub):
    user = get_user(uid)
    if not wallet_enabled(user):
        return  # Legacy accounts must be classified before enabling renewal grants.
    cutoff = integer(user.get("tokenWalletStartedAt"))
    if not cutoff:
        raise RuntimeError("Wallet enrollment timestamp missing")
    source = sub["id"]
    candidates = []
    # Annual/multi-year plans: bound the catch-up work and fail visibly if exceeded.
    for invoice in stripe.Invoice.list(subscription=source, status="paid", limit=100).auto_paging_iter():
        if integer(invoice.get("created")) < cutoff - DAY:
            break
        if invoice.get("billing_reason") != "subscription_cycle" or invoice.get("status") != "paid":
            continue
        if invoice_subscription(invoice) != source or invoice.get("currency") != "usd" or integer(invoice.get("amount_paid")) <= 0:
            continue
        if get_record(uid, "GRANT#renewal:" + invoice["id"]):
            continue
        lines = []
        for line in stripe.Invoice.list_lines(invoice["id"], limit=100).auto_paging_iter():
            if line.get("type") == "subscription" and not line.get("proration", False):
                lines.append(line)
        if len(lines) != 1:
            raise RuntimeError("Renewal invoice requires single-plan review")
        line = lines[0]
        start = integer((line.get("period") or {}).get("start"))
        end = integer((line.get("period") or {}).get("end"))
        if start < cutoff or start == integer(sub.get("trial_end")):
            continue  # Historical periods and trial conversion are not renewals.
        price = line.get("price") or {}
        recurring = price.get("recurring") or {}
        years = integer(recurring.get("interval_count"))
        if (recurring.get("interval") != "year" or years not in (1, 3)
                or integer(price.get("unit_amount")) != PLANS[years][0]
                or integer(line.get("quantity"), 1) != 1 or end <= start):
            raise RuntimeError("Renewal price/period does not match catalog")
        candidates.append((start, end, invoice["id"], PLANS[years][1]))
        if len(candidates) > 24:
            raise RuntimeError("Renewal catch-up exceeds safe batch; review required")
    from token_wallet import renew as wallet_renew
    for start, end, invoice_id, count in sorted(candidates):
        user = get_user(uid)
        values = wallet_renew({**user, **wallet_access_fields(uid)}, source, start, end, count, invoice_id, now())
        audit = {"user_id": uid, "record_id": "GRANT#renewal:" + invoice_id,
                 "tokens": count, "sourceId": source, "periodStart": start, "periodEnd": end,
                 "appliedAt": now(), "invoiceId": invoice_id}
        transaction(uid, token, [
            {"Put": {"TableName": BILLING_NAME, "Item": encode(audit),
                     "ConditionExpression": "attribute_not_exists(record_id)"}},
            wallet_update(USERS_NAME, user, {**wallet_access_fields(uid), **values})])
