"""Stripe webhook replacement. Handler: webhook.lambda_handler."""
import base64
import json
import os

import stripe
from billing_core import (APIError, get_record, get_user, integer, invoice_subscription, object_id,
                          reconcile, result, sync_payment, sync_setup, sync_subscription, user_lock)

EVENT_TYPES = {"customer.subscription.created", "customer.subscription.updated", "customer.subscription.deleted",
               "customer.subscription.paused", "customer.subscription.resumed", "invoice.paid",
               "invoice.payment_failed", "payment_intent.succeeded", "setup_intent.succeeded"}


def lambda_handler(event, context):
    secret = os.environ.get("STRIPE_WEBHOOK_SECRET", "")
    if not secret or not stripe.api_key:
        return result(500, {"error": "Webhook is not configured"})
    headers = {str(k).lower(): v for k, v in (event.get("headers") or {}).items()}
    try:
        raw = event.get("body") or ""
        if event.get("isBase64Encoded"):
            raw = base64.b64decode(raw)
        verified = stripe.Webhook.construct_event(raw, headers.get("stripe-signature", ""), secret)
    except Exception as e:
        if isinstance(e, ValueError) or type(e).__name__ == "SignatureVerificationError":
            return result(400, {"error": "Invalid signature"})
        raise
    data = verified.to_dict_recursive()
    typ, eid = data["type"], data["id"]
    if typ not in EVENT_TYPES:
        return result(200, {"ignored": True})
    obj = data["data"]["object"]
    md = obj.get("metadata") or {}
    sub_id = ""
    try:
        if typ.startswith("customer.subscription."):
            sub_id = obj["id"]
        elif typ.startswith("invoice."):
            sub_id = invoice_subscription(obj)
            if not sub_id:
                return result(200, {"ignored": True})
        if sub_id:
            md = (stripe.Subscription.retrieve(sub_id).get("metadata") or {})
        # Recurring invoice PaymentIntents are handled by invoice.paid, not twice.
        if typ == "payment_intent.succeeded" and md.get("purchase_type") not in {"token_pack", "yearly_subscription"}:
            return result(200, {"ignored": True})
        if typ == "setup_intent.succeeded" and md.get("billing_version") != "2":
            return result(200, {"ignored": True})
        uid = md.get("user_id")
        if not uid:
            raise RuntimeError("LookSee billing event is missing user_id metadata")
        if (typ == "customer.subscription.deleted" or (typ == "customer.subscription.updated" and obj.get("status") == "canceled")) and not get_user(uid):
            print(json.dumps({"message": "Ignoring cancellation webhook for deleted account", "eventId": eid, "eventType": typ}))
            return result(200, {"ignored": True, "reason": "user_deleted"})
        with user_lock(uid, context) as token:
            # Every subscription is fetched again UNDER the per-user lock, so
            # out-of-order deliveries cannot overwrite state with stale payloads.
            if sub_id:
                sync_subscription(uid, token, sub_id)
            elif typ == "payment_intent.succeeded":
                sync_payment(uid, token, obj["id"], integer(data["created"]), eid)
            elif typ == "setup_intent.succeeded":
                sync_setup(uid, token, obj["id"])
            reconcile(uid, token)
        print(json.dumps({"message": "Billing event reconciled", "eventId": eid, "eventType": typ}))
        return result(200, {"success": True})
    except Exception as e:
        print(json.dumps({"message": "Billing event requires retry", "eventId": eid, "eventType": typ,
                          "errorType": type(e).__name__, "reason": str(e)[:250]}))
        # Includes lock contention: return non-2xx so Stripe retries.
        return result(500, {"error": "Webhook processing failed; retry required"})
