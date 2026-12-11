"""Read-only transaction history combining Stripe charges/invoices with LookSeeBillingState."""
import os


def _g(obj, key, default=None):
    if obj is None:
        return default
    if isinstance(obj, dict):
        val = obj.get(key, default)
        return default if val is None else val
    try:
        val = obj.get(key, default)
        return default if val is None else val
    except Exception:
        val = getattr(obj, key, default)
        return default if val is None else val


def _safe_int(val, default=0):
    try:
        if val is None or isinstance(val, bool):
            return default
        return int(val)
    except Exception:
        return default


def _plan_title(years, is_trial=False, kind="recurring", billing_reason=""):
    y = _safe_int(years, 0)
    if is_trial:
        return f"{y}-Year Business Free Trial" if y > 0 else "Business Free Trial"
    if kind == "fixed":
        return f"{y}-Year Business Pass" if y > 0 else "Business Pass"
    if billing_reason == "subscription_cycle":
        return f"{y}-Year Business Renewal" if y > 0 else "Business Subscription Renewal"
    return f"{y}-Year Business Subscription" if y > 0 else "Business Subscription"


def _token_title(tokens):
    t = _safe_int(tokens, 0)
    if t == 1:
        return "1 Landmark Token"
    if t > 1:
        return f"{t} Landmark Tokens"
    return "Landmark Token Pack"


def _card_summary(charge):
    pmd = _g(charge, "payment_method_details") or {}
    card = _g(pmd, "card") or {}
    brand = str(_g(card, "brand", "") or "").strip()
    last4 = str(_g(card, "last4", "") or "").strip()
    if brand and last4:
        brand_label = {
            "amex": "Amex",
            "mastercard": "Mastercard",
            "visa": "Visa",
            "discover": "Discover",
        }.get(brand.lower(), brand.title())
        return f"{brand_label} •••• {last4}"
    ptype = str(_g(pmd, "type", "") or "").strip()
    if ptype:
        return ptype.replace("_", " ").title()
    return ""


def get_billing_history(uid, stripe_mod, get_user_fn, records_fn, integer_fn):
    if not getattr(stripe_mod, "api_key", None):
        stripe_mod.api_key = os.environ.get("STRIPE_SECRET_KEY", "")

    user = get_user_fn(uid) or {}
    ents = list(records_fn(uid, "ENT#") or [])
    grants = list(records_fn(uid, "GRANT#") or [])
    orders = list(records_fn(uid, "ORDER#") or [])

    ent_by_source = {}
    for e in ents:
        sid = str(e.get("sourceId") or "").strip()
        if sid:
            ent_by_source[sid] = e

    grant_by_pi = {}
    grant_by_sub = {}
    for g in grants:
        rid = str(g.get("record_id") or "")
        tokens = integer_fn(g.get("tokens"))
        if rid.startswith("GRANT#payment:"):
            grant_by_pi[rid.split("GRANT#payment:", 1)[1]] = g
        elif rid.startswith("GRANT#initial-paid:"):
            grant_by_sub[rid.split("GRANT#initial-paid:", 1)[1]] = g
        elif rid.startswith("GRANT#renewal:") and tokens > 0:
            grant_by_sub.setdefault(rid.split("GRANT#renewal:", 1)[1], g)

    order_by_source = {}
    for o in orders:
        for k in ("sourceId", "paymentIntentId", "subscriptionId"):
            v = str(o.get(k) or "").strip()
            if v:
                order_by_source[v] = o

    customer_id = str(user.get("stripeCustomerId") or "").strip()
    if not customer_id:
        sub_id = str(user.get("stripeSubscriptionId") or "").strip()
        if not sub_id:
            for e in ents:
                if e.get("kind") == "recurring" and str(e.get("sourceId") or "").startswith("sub_"):
                    sub_id = str(e["sourceId"])
                    break
        if sub_id:
            try:
                sub_obj = stripe_mod.Subscription.retrieve(sub_id)
                customer_id = str(_g(sub_obj, "customer", "") or "").strip()
            except Exception as exc:
                print(f"[billing_history] Subscription.retrieve({sub_id}) failed: {type(exc).__name__}: {exc}")

    charges = []
    invoices = []
    stripe_error = None
    if customer_id:
        try:
            ch_list = stripe_mod.Charge.list(customer=customer_id, limit=50)
            charges = list(_g(ch_list, "data", []) or [])
        except Exception as exc:
            err = f"{type(exc).__name__}: {exc}"
            print(f"[billing_history] Charge.list({customer_id}) failed: {err}")
            if "No such customer" not in err and getattr(exc, "code", "") != "resource_missing":
                stripe_error = err
        try:
            inv_list = stripe_mod.Invoice.list(customer=customer_id, limit=50)
            invoices = list(_g(inv_list, "data", []) or [])
        except Exception as exc:
            err = f"{type(exc).__name__}: {exc}"
            print(f"[billing_history] Invoice.list({customer_id}) failed: {err}")
            if not stripe_error and "No such customer" not in err and getattr(exc, "code", "") != "resource_missing":
                stripe_error = err

    inv_by_id = {}
    inv_by_charge = {}
    inv_by_pi = {}
    for inv in invoices:
        iid = str(_g(inv, "id", "") or "")
        if iid:
            inv_by_id[iid] = inv
        ch_id = str(_g(inv, "charge", "") or "")
        if ch_id:
            inv_by_charge[ch_id] = inv
        pi_id = str(_g(inv, "payment_intent", "") or "")
        if pi_id:
            inv_by_pi[pi_id] = inv

    transactions = []
    matched_invoices = set()
    matched_sources = set()

    for ch in charges:
        ch_id = str(_g(ch, "id", "") or "")
        pi_id = str(_g(ch, "payment_intent", "") or "")
        inv_id = str(_g(ch, "invoice", "") or "")
        inv = inv_by_id.get(inv_id) or inv_by_charge.get(ch_id) or inv_by_pi.get(pi_id)
        if inv:
            matched_invoices.add(str(_g(inv, "id", "") or ""))

        sub_id = str(_g(inv, "subscription", "") or "") if inv else ""
        billing_reason = str(_g(inv, "billing_reason", "") or "") if inv else ""
        meta = _g(ch, "metadata") or {}

        if pi_id:
            matched_sources.add(pi_id)
        if sub_id:
            matched_sources.add(sub_id)

        amount_cents = _safe_int(_g(ch, "amount", 0))
        refunded_cents = _safe_int(_g(ch, "amount_refunded", 0))
        currency = str(_g(ch, "currency", "usd") or "usd").upper()
        ch_status = str(_g(ch, "status", "") or "").lower()
        paid = bool(_g(ch, "paid", False))
        fully_refunded = bool(_g(ch, "refunded", False)) or (amount_cents > 0 and refunded_cents >= amount_cents)

        if fully_refunded:
            norm_status = "refunded"
        elif refunded_cents > 0:
            norm_status = "partially_refunded"
        elif ch_status == "succeeded" or paid:
            norm_status = "paid"
        elif ch_status == "pending":
            norm_status = "pending"
        else:
            norm_status = "failed"

        grant = grant_by_pi.get(pi_id)
        ent = ent_by_source.get(pi_id) or ent_by_source.get(sub_id)
        order = order_by_source.get(pi_id) or order_by_source.get(sub_id)
        order_kind = str((order or {}).get("kind") or (order or {}).get("purchaseType") or "")

        tokens_granted = 0
        category = "other"
        title = ""

        if ent:
            category = "subscription"
            title = _plan_title(
                ent.get("years"),
                is_trial=False,
                kind=str(ent.get("kind") or "recurring"),
                billing_reason=billing_reason,
            )
            init_grant = grant_by_sub.get(sub_id) if sub_id else None
            if grant:
                tokens_granted = integer_fn(grant.get("tokens"))
            elif init_grant and billing_reason in ("", "subscription_create"):
                tokens_granted = integer_fn(init_grant.get("tokens"))
            elif order:
                tokens_granted = integer_fn(order.get("tokens"))
        elif grant or order_kind == "token_pack":
            tokens_granted = integer_fn((grant or {}).get("tokens")) or integer_fn((order or {}).get("tokens"))
            title = _token_title(tokens_granted)
            category = "token_pack"
        elif order_kind in ("yearly_subscription", "subscription", "fixed"):
            category = "subscription"
            title = _plan_title(order.get("years") or order.get("planYears"), billing_reason=billing_reason)
            tokens_granted = integer_fn(order.get("tokens"))
        elif str(_g(meta, "purchaseType", "") or "") == "token_pack":
            tokens_granted = _safe_int(_g(meta, "tokenCount", 0))
            title = _token_title(tokens_granted)
            category = "token_pack"
        else:
            inv_lines = _g(_g(inv, "lines") or {}, "data", []) if inv else []
            line_desc = str(_g(inv_lines[0], "description", "") or "").strip() if inv_lines else ""
            ch_desc = str(_g(ch, "description", "") or "").strip()
            if sub_id or inv:
                category = "subscription"
            title = line_desc or ch_desc or "LookSee Purchase"

        card_text = _card_summary(ch)
        subtitle_parts = []
        if card_text:
            subtitle_parts.append(card_text)
        if tokens_granted > 0 and category == "subscription":
            subtitle_parts.append(f"+{tokens_granted} tokens included")
        elif refunded_cents > 0 and not fully_refunded:
            subtitle_parts.append(f"Refunded ${refunded_cents / 100:.2f}")

        receipt_url = str(_g(ch, "receipt_url", "") or "").strip()
        if not receipt_url and inv:
            receipt_url = str(_g(inv, "hosted_invoice_url", "") or _g(inv, "invoice_pdf", "") or "").strip()

        transactions.append({
            "id": ch_id or pi_id or f"ch_{_safe_int(_g(ch, 'created', 0))}",
            "referenceId": pi_id or ch_id,
            "title": title,
            "subtitle": " · ".join(subtitle_parts),
            "category": category,
            "status": norm_status,
            "amountCents": amount_cents,
            "amountRefundedCents": refunded_cents,
            "currency": currency,
            "createdAt": _safe_int(_g(ch, "created", 0)),
            "paymentMethod": card_text,
            "tokens": tokens_granted,
            "receiptUrl": receipt_url,
        })

    # Include $0 free trial invoices or invoices not backed by a Charge
    for inv in invoices:
        iid = str(_g(inv, "id", "") or "")
        if not iid or iid in matched_invoices:
            continue
        inv_status = str(_g(inv, "status", "") or "").lower()
        if inv_status not in ("paid", "open"):
            continue
        amount_paid = _safe_int(_g(inv, "amount_paid", 0))
        billing_reason = str(_g(inv, "billing_reason", "") or "")
        sub_id = str(_g(inv, "subscription", "") or "")
        ent = ent_by_source.get(sub_id)
        is_trial_inv = amount_paid == 0 and (
            billing_reason == "subscription_create"
            or (ent and bool(ent.get("isTrial")))
        )
        if amount_paid == 0 and not is_trial_inv:
            continue
        if sub_id:
            matched_sources.add(sub_id)
        title = _plan_title(
            ent.get("years") if ent else 0,
            is_trial=is_trial_inv,
            kind="recurring",
            billing_reason=billing_reason,
        )
        receipt_url = str(_g(inv, "hosted_invoice_url", "") or _g(inv, "invoice_pdf", "") or "").strip()
        transactions.append({
            "id": iid,
            "referenceId": sub_id or iid,
            "title": title,
            "subtitle": "Free trial period" if is_trial_inv else "Subscription invoice",
            "category": "trial" if is_trial_inv else "subscription",
            "status": "trial" if is_trial_inv else ("paid" if inv_status == "paid" else "pending"),
            "amountCents": amount_paid,
            "amountRefundedCents": 0,
            "currency": str(_g(inv, "currency", "usd") or "usd").upper(),
            "createdAt": _safe_int(_g(inv, "created", 0)),
            "paymentMethod": "",
            "tokens": 0,
            "receiptUrl": receipt_url,
        })

    # Fallback: surface DynamoDB entitlements / token purchases not returned by Stripe
    for e in ents:
        sid = str(e.get("sourceId") or "").strip()
        if not sid or sid in matched_sources:
            continue
        matched_sources.add(sid)
        is_trial = bool(e.get("isTrial"))
        order = order_by_source.get(sid)
        plan_cents = integer_fn(e.get("planCents"))
        order_amount = integer_fn((order or {}).get("amount"))
        amount_cents = 0 if is_trial else max(plan_cents, order_amount)
        grant = grant_by_pi.get(sid) or grant_by_sub.get(sid)
        tokens_inc = integer_fn((grant or {}).get("tokens")) or integer_fn((order or {}).get("tokens"))
        subtitle = "Free trial period" if is_trial else (
            f"+{tokens_inc} tokens included" if tokens_inc > 0 else "Recorded membership"
        )
        transactions.append({
            "id": f"ent_{sid}",
            "referenceId": sid,
            "title": _plan_title(e.get("years"), is_trial=is_trial, kind=str(e.get("kind") or "recurring")),
            "subtitle": subtitle,
            "category": "trial" if is_trial else "subscription",
            "status": "trial" if is_trial else ("paid" if str(e.get("status") or "").lower() in ("paid", "active", "canceled") else str(e.get("status") or "paid").lower()),
            "amountCents": amount_cents,
            "amountRefundedCents": 0,
            "currency": "USD",
            "createdAt": integer_fn(e.get("activatedAt")),
            "paymentMethod": "",
            "tokens": tokens_inc,
            "receiptUrl": "",
        })

    for pi_id, g in grant_by_pi.items():
        if pi_id in matched_sources:
            continue
        matched_sources.add(pi_id)
        order = order_by_source.get(pi_id)
        tokens = integer_fn(g.get("tokens")) or integer_fn((order or {}).get("tokens"))
        amount_cents = integer_fn((order or {}).get("amount"))
        transactions.append({
            "id": f"grant_{pi_id}",
            "referenceId": pi_id,
            "title": _token_title(tokens),
            "subtitle": "Token pack purchase" if amount_cents > 0 else "Token credit",
            "category": "token_pack",
            "status": "paid",
            "amountCents": amount_cents,
            "amountRefundedCents": 0,
            "currency": "USD",
            "createdAt": integer_fn(g.get("appliedAt")) or integer_fn((order or {}).get("createdAt")),
            "paymentMethod": "",
            "tokens": tokens,
            "receiptUrl": "",
        })

    transactions.sort(key=lambda t: t.get("createdAt", 0), reverse=True)

    total_spent_cents = sum(
        max(0, t["amountCents"] - t["amountRefundedCents"])
        for t in transactions
        if t["status"] in ("paid", "partially_refunded")
    )

    resp = {
        "transactions": transactions,
        "summary": {
            "totalSpentCents": total_spent_cents,
            "transactionCount": len(transactions),
            "currency": transactions[0]["currency"] if transactions else "USD",
            "activePlanYears": integer_fn(user.get("activePlanYears")),
            "activePlanCents": integer_fn(user.get("activePlanCents")),
            "subscriptionExpiresAt": integer_fn(user.get("subscriptionExpiresAt")),
            "cancelAtPeriodEnd": bool(user.get("subscriptionCancelAtPeriodEnd")),
            "isFreeTrial": bool(user.get("isFreeTrial")),
            "tokenBalance": integer_fn(user.get("tokenBalance")),
        },
    }
    if stripe_error:
        resp["partialWarning"] = "Some Stripe receipt details could not be loaded."
    return resp
