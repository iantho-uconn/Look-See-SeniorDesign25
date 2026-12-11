"""Authenticated replacement for POST /checkout. Handler: checkout.lambda_handler."""
import base64
import json
import os
import uuid
import cbor2
import hashlib
from datetime import datetime, timezone

from cryptography import x509
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.backends import default_backend

import boto3
import stripe
import trial_ledger
import device_check
import text_moderation
from billing_core import (
    APIError, BASE_GROUP, BILLING_NAME, PLANS, USERS_NAME, aggregate, billing, encode,
    get_record, get_user, integer, now, object_id, reconcile, records, result,
    save_record, transaction, update_user, user_lock, validate_purchase,
)

s3 = boto3.client("s3")
UPLOAD_BUCKET = os.environ.get("UPLOAD_BUCKET", "looksee-app-uploads")
MEDIA_CDN_HOST = os.environ.get("MEDIA_CDN_HOST", "d1fjsmhmay9z6x.cloudfront.net")
USERNAMES_TABLE = os.environ.get("USERNAMES_TABLE_NAME", "LookSeeUsernames")
PUBLISHABLE_KEY = os.environ.get("STRIPE_PUBLISHABLE_KEY", "")


def authenticated_user(event, body):
    claims = (((event.get("requestContext") or {}).get("authorizer") or {}).get("jwt") or {}).get("claims") or {}
    uid = claims.get("sub", "")
    if not uid:
        raise APIError(401, "ERR_AUTH_REQUIRED")
    if body.get("userId") and body["userId"] != uid:
        raise APIError(403, "User ID does not match signed-in account")
    email = claims.get("email", "") if str(claims.get("email_verified", "")).lower() == "true" else ""
    return uid, email


def profile_action(uid, token, body, email):
    kind = body["purchaseType"]
    user = get_user(uid)

    # 🚀 APP ATTEST REGISTRATION (PHASE 1 - SAVES DER, PEM, AND COSE)
    if kind == "register_device":
        try:
            challenge = str(body.get("challenge", ""))
            key_id = str(body.get("keyId", ""))
            attestation_base64 = str(body.get("attestation", ""))

            if not challenge or not key_id or not attestation_base64:
                raise APIError(400, "Missing required App Attest parameters")

            attestation_bytes = base64.b64decode(attestation_base64)
            attestation_dict = cbor2.loads(attestation_bytes)

            public_key = None
            stored_cose_b64 = ""

            att_stmt = attestation_dict.get(b'attStmt') or attestation_dict.get('attStmt') or {}
            x5c = att_stmt.get(b'x5c') or att_stmt.get('x5c')
            if x5c and len(x5c) > 0:
                cert = x509.load_der_x509_certificate(x5c[0], default_backend())
                public_key = cert.public_key()

            auth_data = attestation_dict.get(b'authData') or attestation_dict.get('authData')
            if auth_data and len(auth_data) >= 55:
                cred_id_len = int.from_bytes(auth_data[53:55], 'big')
                cose_key_bytes = auth_data[55 + cred_id_len:]
                stored_cose_b64 = base64.b64encode(cose_key_bytes).decode('utf-8')
                if public_key is None:
                    cose_key = cbor2.loads(cose_key_bytes)
                    x = cose_key.get(-2)
                    y = cose_key.get(-3)
                    public_numbers = ec.EllipticCurvePublicNumbers(
                        int.from_bytes(x, 'big'),
                        int.from_bytes(y, 'big'),
                        ec.SECP256R1()
                    )
                    public_key = public_numbers.public_key(default_backend())

            if public_key is None:
                raise ValueError("Could not extract public key from attestation payload")

            der_bytes = public_key.public_bytes(
                encoding=serialization.Encoding.DER,
                format=serialization.PublicFormat.SubjectPublicKeyInfo
            )
            pem_bytes = public_key.public_bytes(
                encoding=serialization.Encoding.PEM,
                format=serialization.PublicFormat.SubjectPublicKeyInfo
            )

            fields_to_save = {
                "appAttestKeyId": key_id,
                "appAttestPublicKeyDER": base64.b64encode(der_bytes).decode('utf-8'),
                "appAttestPublicKeyPEM": pem_bytes.decode('utf-8'),
                "appAttestCounter": 0,
            }
            if stored_cose_b64:
                fields_to_save["appAttestPublicKey"] = stored_cose_b64

            update_user(uid, token, fields_to_save)

            print(f"✅ Securely saved App Attest Public Key (DER + PEM) for user {uid}")
            return {"success": True}

        except Exception as e:
            print(f"❌ Failed to decode or save App Attest payload: {str(e)}")
            raise APIError(400, "Invalid App Attest Payload")

    if kind == "init_user":
        fields = {}
        if not user.get("created_at"):
            fields["created_at"] = datetime.now(timezone.utc).isoformat()
        if not user.get("tier"):
            fields["tier"] = "authenticated"
        if email:
            old_email = str(user.get("email") or "").strip().lower()
            if old_email and old_email != email.strip().lower():
                fields["previousEmail"] = old_email
            fields["email"] = email
            if user.get("trialUsed") or user.get("isFreeTrial"):
                trial_ledger.record_trial_usage(emails=[old_email, email], source="email_sync")
        if fields:
            update_user(uid, token, fields)
        return {"success": True}
    if kind == "init_image_upload":
        content_type = body.get("contentType", "image/jpeg")
        extensions = {"image/jpeg": ".jpg", "image/png": ".png", "image/webp": ".webp"}
        if content_type not in extensions:
            raise APIError(400, "Unsupported image type")
        role = body.get("role", "image")
        if role not in {"image", "user_profile", "business_logo", "store_logo", "landmark_thumbnail"}:
            raise APIError(400, "Unsupported image role")
        if role == "user_profile":
            prefix = "avatars"
        elif role == "landmark_thumbnail":
            prefix = "thumbnails"
        else:
            prefix = "logos"
        key = f"public/{prefix}/{uid}_{uuid.uuid4().hex}{extensions[content_type]}"
        upload = s3.generate_presigned_post(
            Bucket=UPLOAD_BUCKET,
            Key=key,
            Fields={"Content-Type": content_type},
            Conditions=[["content-length-range", 1, 15728640], ["eq", "$Content-Type", content_type]],
            ExpiresIn=300,
        )
        final_url = (
            f"https://{MEDIA_CDN_HOST}/{key}"
            if role == "landmark_thumbnail"
            else f"https://{UPLOAD_BUCKET}.s3.amazonaws.com/{key}"
        )
        return {"uploadUrl": upload, "finalImageUrl": final_url}
    if kind == "update_profile":
        names = ("storeName", "phoneNumber", "storeWebsite", "storeAddress", "storeBio", "storeLogoUrl")
        fields = {k: str(body.get(k, "")) for k in names}
        if any(len(v) > 10000 for v in fields.values()):
            raise APIError(400, "Profile field too long")
        text_moderation.check_or_raise(
            {"store name": fields["storeName"], "store bio": fields["storeBio"], "store address": fields["storeAddress"]},
            APIError, 400,
        )
        update_user(uid, token, fields)
        return {"success": True, "logoUrl": fields["storeLogoUrl"]}
    if kind == "update_user_identity":
        desired = str(body.get("username", "")).strip().lower()
        current = user.get("username", "")
        image_url = str(body.get("profileImageUrl", ""))
        fields = {}
        if desired:
            if len(desired) > 64:
                raise APIError(400, "Username too long")
            text_moderation.check_or_raise({"username": desired}, APIError, 400)
            fields["username"] = desired
        if image_url:
            fields["profileImageUrl"] = image_url
        if email:
            fields["email"] = email
        if desired and desired != current:
            actions = [{"Put": {"TableName": USERNAMES_TABLE,
                        "Item": encode({"username": desired, "user_id": uid}),
                        "ConditionExpression": "attribute_not_exists(username) OR user_id = :u",
                        "ExpressionAttributeValues": encode({":u": uid})}}]
            if current:
                actions.append({"Delete": {"TableName": USERNAMES_TABLE, "Key": encode({"username": current}),
                               "ConditionExpression": "attribute_not_exists(username) OR user_id = :u",
                               "ExpressionAttributeValues": encode({":u": uid})}})
            names = {f"#k{i}": k for i, k in enumerate(fields)}
            vals = {f":v{i}": v for i, v in enumerate(fields.values())}
            actions.append({"Update": {"TableName": USERS_NAME, "Key": encode({"user_id": uid}),
                           "UpdateExpression": "SET " + ", ".join(f"#k{i} = :v{i}" for i in range(len(fields))),
                           "ExpressionAttributeNames": names, "ExpressionAttributeValues": encode(vals)}})
            try:
                transaction(uid, token, actions)
            except Exception as e:
                if getattr(e, "response", {}).get("Error", {}).get("Code") == "TransactionCanceledException":
                    raise APIError(409, "Username unavailable or profile update in progress") from e
                raise
        elif fields:
            update_user(uid, token, fields)
        return {"success": True, "username": desired or current, "profileImageUrl": image_url or user.get("profileImageUrl", "")}
    raise APIError(400, "Unsupported profile operation")


def get_customer(uid, token, email, order):
    customer_id = get_user(uid).get("stripeCustomerId", "")
    if customer_id:
        try:
            customer = stripe.Customer.retrieve(customer_id)
        except Exception as exc:
            raise APIError(409, "Stored billing customer could not be verified. Billing review required.") from exc
        if customer.get("deleted") or customer.get("id") != customer_id:
            raise APIError(409, "Stored billing customer requires review.")
        if (customer.get("metadata") or {}).get("user_id") != uid:
            raise APIError(409, "Billing customer ownership requires review.")
        return customer_id
    customer = stripe.Customer.create(email=email or None, metadata={"user_id": uid},
                                      idempotency_key="customer:" + uid + ":" + order["orderId"])
    update_user(uid, token, {"stripeCustomerId": customer["id"]})
    return customer["id"]


def begin_purchase(uid, token, email, body):
    selection = validate_purchase(body)
    request_id = str(body.get("checkoutRequestId", ""))
    try:
        request_id = str(uuid.UUID(request_id))
    except ValueError as e:
        raise APIError(400, "App update required: checkoutRequestId is missing") from e
    record_id = "ORDER#" + request_id
    order = get_record(uid, record_id)
    if order:
        if any(order.get(k) != v for k, v in selection.items()):
            raise APIError(409, "Checkout request ID was reused for a different purchase")
        if order.get("status") == "CONFIRMED":
            return {"orderId": request_id, "confirmed": True}
        if order.get("status") == "REJECTED_TRIAL":
            raise APIError(403, order.get("rejectionReason", "Free trial already used or unavailable"))
        if order.get("status") == "CANCELED":
            raise APIError(409, "Checkout was canceled. Start a new checkout.")
        if now() - integer(order["createdAt"]) >= 23 * 3600:
            raise APIError(409, "Checkout expired. Start a new checkout.")
    else:
        user = reconcile(uid, token)
        if user.get("billingReviewRequired") and selection["kind"] != "token_pack":
            raise APIError(409, "Your existing plan needs a billing review before changing plans")
        active = user.get("billingLifecycleStatus") == "ACTIVE" or user.get("tier") == "business" or bool(user.get("hasActiveSubscription"))
        if selection["kind"] == "token_pack" and (not active or user.get("isFreeTrial")):
            raise APIError(403, "A paid Business plan is required to buy tokens")
        candidate_emails = {email, user.get("email", ""), user.get("previousEmail", ""), user.get("userEmail", "")}
        dc_token = str(body.get("appleDeviceCheckToken") or "").strip()
        dc_host = ""
        if selection["trial"]:
            if (active or user.get("trialUsed")
                or integer(user.get("tokenBalance")) > 0
                or any(e.get("accessUntil", 0) for e in records(uid, "ENT#"))
                or trial_ledger.any_email_used(candidate_emails)):
                raise APIError(403, "Free trial already used or unavailable")
            is_stripe_test = os.environ.get("STRIPE_SECRET_KEY", "").startswith("sk_test_")
            skip_device_check = is_stripe_test and os.environ.get("SKIP_DEVICECHECK", "false").strip().lower() == "true"
            if dc_token and not skip_device_check:
                dc_used, dc_host = device_check.check_trial_used(dc_token)
                if dc_used:
                    raise APIError(403, "This device has already been used for a LookSee free trial.")
        if selection["kind"] == "yearly_subscription" and active and not user.get("isFreeTrial"):
            if selection["planCents"] <= integer(user.get("activePlanCents")):
                raise APIError(409, "This plan is already covered by your active membership")
        pending = user.get("billingPendingOrderId", "")
        if pending:
            previous = get_record(uid, "ORDER#" + pending)
            if previous and previous.get("status") not in {"CONFIRMED", "CANCELED"}:
                if all(previous.get(k) == v for k, v in selection.items()) and now() - integer(previous["createdAt"]) < 23 * 3600:
                    order, request_id, record_id = previous, pending, previous["record_id"]
                else:
                    # Automatically cancel the superseded pending order so the user isn't stuck
                    # Do not replace an order until cancellation is confirmed.
                    cancel_pending(uid, token, pending)
        if not order:
            order = {"record_id": record_id, "orderId": request_id, **selection, "createdAt": now(), "status": "PENDING",
                     "replacesSubscriptions": [e["sourceId"] for e in records(uid, "ENT#")
                                               if e["kind"] == "recurring" and e.get("status") not in {"canceled", "incomplete_expired"}]
                                               if selection["kind"] == "yearly_subscription" else []}
            if selection["trial"] and dc_token:
                order["deviceCheckToken"] = dc_token
                order["deviceCheckHost"] = dc_host
            save_record(uid, token, order)
        fields = {"billingPendingOrderId": request_id}
        if selection["trial"]:
            fields["trialReservedBy"] = request_id
        update_user(uid, token, fields)
    if not PUBLISHABLE_KEY or not stripe.api_key:
        raise RuntimeError("Stripe keys are not configured")
    customer = get_customer(uid, token, email, order)
    metadata = {"user_id": uid, "order_id": request_id, "billing_version": "2",
                "purchase_type": order["kind"], "plan_years": str(order["years"]), "tokens_bought": str(order["tokens"])}
    source = order.get("sourceId", "")
    if order["kind"] == "token_pack" or order["years"] == 5:
        pi = stripe.PaymentIntent.retrieve(source) if source else stripe.PaymentIntent.create(
            amount=integer(order["amount"]), currency="usd", customer=customer,
            payment_method_types=["card"], metadata=metadata, idempotency_key="payment:" + request_id)
        order["sourceId"] = pi["id"]
        client_secret = pi["client_secret"]
    else:
        if source:
            sub = stripe.Subscription.retrieve(source, expand=["latest_invoice.payment_intent", "pending_setup_intent"])
        else:
            product = stripe.Product.create(name=f"LookSee Business ({order['years']} Year)", idempotency_key="product:" + request_id)
            args = {"customer": customer, "items": [{"price_data": {"currency": "usd", "product": product["id"],
                    "unit_amount": integer(order["planCents"]), "recurring": {"interval": "year", "interval_count": integer(order["years"])}}}],
                    "payment_behavior": "default_incomplete", "payment_settings": {"save_default_payment_method": "on_subscription", "payment_method_types": ["card"]},
                    "expand": ["latest_invoice.payment_intent", "pending_setup_intent"], "metadata": metadata}
            if order["trial"]:
                args["trial_period_days"] = 14
                args["trial_settings"] = {"end_behavior": {"missing_payment_method": "cancel"}}
            elif integer(order.get("addonCents")):
                args["add_invoice_items"] = [{"price_data": {"currency": "usd", "product": product["id"], "unit_amount": integer(order["addonCents"])}, "quantity": 1}]
            sub = stripe.Subscription.create(**args, idempotency_key="subscription:" + request_id)
        order["sourceId"] = sub["id"]
        save_record(uid, token, order)
        if order["trial"]:
            setup = sub.get("pending_setup_intent")
            if not setup and order.get("setupIntentId"):
                setup = stripe.SetupIntent.retrieve(order["setupIntentId"])
            if not setup:
                setup = stripe.SetupIntent.create(
                    customer=customer,
                    payment_method_types=["card"],
                    usage="off_session",
                    metadata={**metadata, "subscription_id": sub["id"]},
                    idempotency_key="trial_setup:" + request_id
                )
            elif isinstance(setup, str):
                setup = stripe.SetupIntent.retrieve(setup)
                stripe.SetupIntent.modify(setup["id"], metadata={**metadata, "subscription_id": sub["id"]})
            else:
                stripe.SetupIntent.modify(setup["id"], metadata={**metadata, "subscription_id": sub["id"]})
            order["setupIntentId"] = setup["id"]
            client_secret = setup["client_secret"]
        else:
            invoice = sub.get("latest_invoice")
            if isinstance(invoice, str):
                invoice = stripe.Invoice.retrieve(invoice, expand=["payment_intent"])
            pi = (invoice or {}).get("payment_intent")
            if isinstance(pi, str):
                pi = stripe.PaymentIntent.retrieve(pi)
            if not pi:
                raise APIError(409, "No payable invoice found. Check purchase status; do not create a replacement SetupIntent.")
            stripe.PaymentIntent.modify(pi["id"], metadata=metadata)
            client_secret = pi["client_secret"]
    save_record(uid, token, order)
    ephemeral = stripe.EphemeralKey.create(customer=customer, stripe_version="2023-10-16")
    return {"setupIntent": client_secret, "ephemeralKey": ephemeral["secret"], "customer": customer,
            "publishableKey": PUBLISHABLE_KEY, "subscriptionId": order["sourceId"] if order["sourceId"].startswith("sub_") else "",
            "orderId": request_id}


def cancel_pending(uid, token, order_id):
    order = get_record(uid, "ORDER#" + order_id)
    if not order:
        raise APIError(404, "Purchase not found")
    if order.get("status") == "CONFIRMED":
        raise APIError(409, "Purchase already completed; cancellation requires the subscription cancellation action")
    if order.get("status") == "CANCELED":
        return {"success": True}
    source = order.get("sourceId", "")
    if source:
        if source.startswith("pi_"):
            pi = stripe.PaymentIntent.retrieve(source)
            if pi.get("status") in {"succeeded", "processing", "requires_capture"}:
                raise APIError(409, "Payment is completed or processing; check purchase status")
            if pi.get("status") != "canceled":
                stripe.PaymentIntent.cancel(source)
        else:
            sub = stripe.Subscription.retrieve(source, expand=["latest_invoice"])
            invoice = sub.get("latest_invoice") or {}
            if isinstance(invoice, str):
                invoice = stripe.Invoice.retrieve(invoice)
            if integer(invoice.get("amount_paid")) > 0 or order.get("setupVerified"):
                raise APIError(409, "Purchase is completing; check purchase status")
            if order.get("setupIntentId"):
                si = stripe.SetupIntent.retrieve(order["setupIntentId"])
                if si.get("status") in {"succeeded", "processing"}:
                    raise APIError(409, "Trial setup is completing; check purchase status")
                if si.get("status") != "canceled":
                    stripe.SetupIntent.cancel(si["id"])
            if sub.get("status") not in {"incomplete", "trialing", "canceled", "incomplete_expired"}:
                raise APIError(409, "Subscription requires billing review")
            if sub.get("status") not in {"canceled", "incomplete_expired"}:
                stripe.Subscription.delete(source, prorate=False, invoice_now=False)
    order["status"] = "CANCELED"
    save_record(uid, token, order)
    fields = {"billingPendingOrderId": ""}
    if order.get("trial") and not get_user(uid).get("trialUsed"):
        fields["trialReservedBy"] = ""
    update_user(uid, token, fields)
    return {"success": True}


def _dispatch_validated(event, context):
    try:
        raw = event.get("body") or "{}"
        if event.get("isBase64Encoded"):
            raw = base64.b64decode(raw)
        body = json.loads(raw) if isinstance(raw, (str, bytes)) else raw
        if not isinstance(body, dict):
            raise APIError(400, "Invalid JSON object")
        uid, email = authenticated_user(event, body)
        kind = body.get("purchaseType", "yearly_subscription")
        with user_lock(uid, context) as token:
            if kind in {"register_device", "init_user", "init_image_upload", "update_user_identity", "update_profile"}:
                return result(200, profile_action(uid, token, body, email))
            if kind == "cancel_pending_checkout":
                return result(200, cancel_pending(uid, token, str(body.get("orderId", ""))))
            if kind == "check_order":
                order = get_record(uid, "ORDER#" + str(body.get("orderId", "")))
                if not order:
                    raise APIError(404, "Purchase not found")
                if order.get("status") == "REJECTED_TRIAL":
                    return result(200, {"confirmed": False, "rejected": True, "orderId": order["orderId"],
                                       "error": order.get("rejectionReason", "Free trial already used with this card or email.")})
                if order.get("status") == "CONFIRMED":
                    user = reconcile(uid, token)
                    return result(200, {"confirmed": True, "orderId": order["orderId"],
                                       "activePlanCents": user.get("activePlanCents", 0), "activePlanYears": user.get("activePlanYears", 0),
                                       "isFreeTrial": user.get("isFreeTrial", False)})
                return result(200, {"confirmed": False, "orderId": order["orderId"]})
            if kind == "confirm_success":
                user = reconcile(uid, token)
                return result(200, {"success": True, "tier": user.get("tier"), "subscriptionExpiresAt": user.get("subscriptionExpiresAt", 0)})
            if kind == "cancel_subscription":
                user = reconcile(uid, token)
                owned = [e for e in records(uid, "ENT#") if e["kind"] == "recurring"]
                supplied = body.get("subscriptionId")
                if supplied and supplied not in {e["sourceId"] for e in owned}:
                    raise APIError(403, "Subscription does not belong to this account")
                for ent in owned:
                    if ent.get("status") not in {"canceled", "incomplete_expired"}:
                        stripe.Subscription.modify(ent["sourceId"], cancel_at_period_end=True)
                user = reconcile(uid, token)
                return result(200, {"success": True, "cancelAtPeriodEnd": bool(owned),
                                   "subscriptionExpiresAt": user.get("subscriptionExpiresAt", 0),
                                   "message": "Renewal canceled. Access continues through your access expiration date." if owned else "This fixed-term pass does not automatically renew."})
            return result(200, begin_purchase(uid, token, email, body))
    except APIError as e:
        return result(e.status, {"error": e.message})
    except (ValueError, TypeError, json.JSONDecodeError):
        return result(400, {"error": "Invalid request"})
    except Exception as e:
        print(json.dumps({"message": "Checkout failed", "errorType": type(e).__name__, "reason": str(e)[:500]}))
        return result(500, {"error": "Checkout could not be completed. Please retry shortly."})


def _preflight(event):
    if not isinstance(event, dict):
        raise APIError(400, "Invalid request")
    rc = event.get("requestContext") or {}
    if not isinstance(rc, dict):
        raise APIError(400, "Invalid request")
    http = rc.get("http") or {}
    if not isinstance(http, dict):
        raise APIError(400, "Invalid request")
    method = event.get("httpMethod") or http.get("method", "")
    if method != "POST":
        raise APIError(405, "Method not allowed")
    raw = event.get("body")
    encoded = event.get("isBase64Encoded", False)
    if not isinstance(raw, str) or not isinstance(encoded, bool) or len(raw) > 1400000:
        raise APIError(400, "Invalid request body")
    if encoded:
        raw = base64.b64decode(raw, validate=True).decode("utf-8")
    if len(raw.encode("utf-8")) > 1000000:
        raise APIError(400, "Request body too large")
    body = json.loads(raw)
    if not isinstance(body, dict):
        raise APIError(400, "Invalid JSON object")
    uid, _ = authenticated_user(event, body)
    if not isinstance(uid, str) or not uid.strip():
        raise APIError(401, "ERR_AUTH_REQUIRED")
    if "userId" in body and (not isinstance(body["userId"], str) or body["userId"] != uid):
        raise APIError(403, "User ID does not match signed-in account")
    kind = body.get("purchaseType", "yearly_subscription")
    allowed = {"yearly_subscription", "token_pack", "register_device", "init_user",
               "init_image_upload", "update_user_identity", "update_profile",
               "cancel_pending_checkout", "check_order", "confirm_success", "cancel_subscription",
               "billing_history"}
    if not isinstance(kind, str) or kind not in allowed:
        raise APIError(400, "Unsupported purchase type")
    if kind in {"yearly_subscription", "token_pack"}:
        for key in ("tokenCount", "amountCents", "planYears", "planCents", "addOnCents"):
            if key in body and (type(body[key]) is not int or body[key] < 0):
                raise APIError(400, "Invalid purchase number")
        validate_purchase(body)
        value = body.get("checkoutRequestId")
        if not isinstance(value, str):
            raise APIError(400, "Missing checkoutRequestId")
        uuid.UUID(value)
    if kind in {"check_order", "cancel_pending_checkout"}:
        value = body.get("orderId")
        if not isinstance(value, str):
            raise APIError(400, "Invalid orderId")
        uuid.UUID(value)
    if kind == "cancel_subscription" and "subscriptionId" in body:
        value = body["subscriptionId"]
        if not isinstance(value, str) or not value.startswith("sub_") or not value.replace("_", "").isalnum():
            raise APIError(400, "Invalid subscriptionId")
    if kind == "init_image_upload":
        if body.get("contentType", "image/jpeg") not in ("image/jpeg", "image/png", "image/webp"):
            raise APIError(400, "Unsupported image type")
        if body.get("role", "image") not in ("image", "user_profile", "business_logo", "store_logo", "landmark_thumbnail"):
            raise APIError(400, "Unsupported image role")
    if kind in {"update_profile", "update_user_identity"}:
        fields = ("storeName", "phoneNumber", "storeWebsite", "storeAddress", "storeBio", "storeLogoUrl") if kind == "update_profile" else ("username", "profileImageUrl")
        for key in fields:
            if key in body and (not isinstance(body[key], str) or len(body[key]) > (64 if key == "username" else 10000)):
                raise APIError(400, "Invalid profile field")
    if kind == "register_device":
        for key in ("keyId", "attestation", "challenge"):
            if not isinstance(body.get(key), str) or not body[key]:
                raise APIError(400, "Missing App Attest parameters")
        base64.b64decode(body["attestation"], validate=True)
    return body, uid, kind


def lambda_handler(event, context):
    try:
        rc = event.get("requestContext") or {} if isinstance(event, dict) else {}
        http = rc.get("http") or {} if isinstance(rc, dict) else {}
        if isinstance(event, dict) and (event.get("httpMethod") or (http.get("method") if isinstance(http, dict) else None)) == "OPTIONS":
            return result(200, {"ok": True})
        body, uid, kind = _preflight(event)
        if kind == "billing_history":
            import billing_history
            return result(200, billing_history.get_billing_history(uid, stripe, get_user, records, integer))
        # Pure reads before acquiring the billing lock. Legacy accounts are not
        # migrated automatically by checkout; no expiry or deletion-date writes.
        if kind in {"yearly_subscription", "token_pack", "check_order", "confirm_success", "cancel_pending_checkout", "cancel_subscription"}:
            user = get_user(uid)
            if user.get("accountDeletionRequestedAt") or user.get("billingReviewRequired"):
                raise APIError(409, "Account billing requires review.")
            known = list(records(uid, "ENT#"))
            if not known and (user.get("stripeSubscriptionId") or integer(user.get("subscriptionExpiresAt")) > 0 or user.get("tier") == "business" or user.get("hasActiveSubscription")):
                raise APIError(409, "Legacy billing requires review. Existing account data has not been changed.")
        clean = {**event, "body": json.dumps(body), "isBase64Encoded": False}
        return _dispatch_validated(clean, context)
    except APIError as exc:
        return result(exc.status, {"error": exc.message})
    except (ValueError, TypeError, UnicodeError, RecursionError):
        return result(400, {"error": "Invalid request"})
    except Exception:
        return result(500, {"error": "Checkout could not be completed. Please retry shortly."})