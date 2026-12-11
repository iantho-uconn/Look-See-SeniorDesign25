import base64
import hashlib
import hmac
import re
import json
import math
import os
import time
import uuid
from decimal import Decimal

import boto3
from boto3.dynamodb.conditions import Key
from concurrent.futures import ThreadPoolExecutor
from botocore.config import Config
from botocore.exceptions import ClientError

import token_wallet

REGION = os.environ.get("AWS_REGION", "us-east-1")
LANDMARKS_TABLE = os.environ.get("LANDMARKS_TABLE", "LookSeeLandmarks")
USERS_TABLE = os.environ.get("USERS_TABLE", "LookSeeUsers")
MOD_TABLE = os.environ.get("MODERATION_LOG_TABLE", "LookSeeModerationLog")
MODELS_BUCKET = os.environ.get("MODELS_BUCKET", "looksee-models")
QUEUE_URL = os.environ.get("QUEUE_URL", "")
JIRA_FN = os.environ.get("JIRA_SUPPORT_FUNCTION", "looksee-jira-support:prod")
BUSINESS_GROUP = os.environ.get("BUSINESS_GROUP", "business-users")

ddb_res = boto3.resource("dynamodb", region_name=REGION)
ddb_client = boto3.client("dynamodb", region_name=REGION)
s3 = boto3.client("s3", region_name=REGION, config=Config(max_pool_connections=64))
sqs = boto3.client("sqs", region_name=REGION)
sns = boto3.client("sns", region_name=REGION)
lam = boto3.client("lambda", region_name=REGION)

landmarks_tbl = ddb_res.Table(LANDMARKS_TABLE)
users_tbl = ddb_res.Table(USERS_TABLE)
mod_tbl = ddb_res.Table(MOD_TABLE)


class DecimalEncoder(json.JSONEncoder):
    def default(self, obj):
        if isinstance(obj, Decimal):
            return int(obj) if obj % 1 == 0 else float(obj)
        return super().default(obj)


def _resp(status_code, body):
    return {
        "statusCode": status_code,
        "headers": {
            "Content-Type": "application/json",
            "Access-Control-Allow-Origin": "*",
            "Access-Control-Allow-Headers": "Content-Type,Authorization",
            "Access-Control-Allow-Methods": "OPTIONS,POST",
        },
        "body": json.dumps(body, cls=DecimalEncoder),
    }


def _now():
    return int(time.time())


def _hash_email(email):
    norm = str(email or "").strip().lower()
    if not norm:
        return ""
    return hashlib.sha256(("looksee-mod:" + norm).encode("utf-8")).hexdigest()


def _sanitize_class_name(label, fallback):
    cleaned = str(label or "").strip().replace("/", "_").replace("\\", "_").replace(" ", "_")
    return cleaned or fallback


def _get_claims(event):
    auth = (event.get("requestContext") or {}).get("authorizer") or {}
    claims = (auth.get("jwt") or {}).get("claims") or auth.get("claims") or {}
    return claims if isinstance(claims, dict) else {}


def _parse_groups(raw):
    if isinstance(raw, list):
        return {str(g).strip() for g in raw if str(g).strip()}
    if not isinstance(raw, str):
        return set()
    cleaned = raw.strip().strip("[]")
    return {g.strip().strip("'\"") for g in cleaned.split(",") if g.strip().strip("'\"")}


def _get_identity(event):
    claims = _get_claims(event)
    uid = str(claims.get("sub") or "").strip()
    email = str(claims.get("email") or "").strip().lower()
    if not uid:
        return None, _resp(401, {"error": "Authentication required."})
    groups = _parse_groups(claims.get("cognito:groups"))
    cg = str(claims.get("custom:group") or "").strip()
    if cg:
        groups.add(cg)
    if BUSINESS_GROUP not in groups:
        return None, _resp(403, {"error": "Business user access required."})
    return {"userId": uid, "email": email, "groups": list(groups)}, None


def _parse_body(event):
    raw = event.get("body") or "{}"
    if event.get("isBase64Encoded"):
        raw = base64.b64decode(raw).decode("utf-8")
    data = json.loads(raw) if isinstance(raw, str) else raw
    if not isinstance(data, dict):
        raise ValueError("Request body must be a JSON object.")
    return data


def _send_push(user_id, title, body, custom_data=None):
    if not user_id:
        return False
    try:
        user_item = users_tbl.get_item(Key={"user_id": str(user_id)}).get("Item") or {}
        endpoint_arn = user_item.get("pushEndpointArn")
        if not endpoint_arn:
            return False
        apns = {"aps": {"alert": {"title": title, "body": body}, "sound": "default"}}
        if custom_data:
            apns.update(custom_data)
        fcm_data = {"title": str(title), "body": str(body)}
        if custom_data:
            for k, v in custom_data.items():
                if v is not None:
                    fcm_data[str(k)] = str(v)
        gcm = {
            "fcmV1Message": {
                "message": {
                    "notification": {"title": str(title), "body": str(body)},
                    "android": {
                        "priority": "HIGH",
                        "notification": {
                            "channel_id": "looksee_push_notifications",
                            "sound": "default",
                        },
                    },
                    "data": fcm_data,
                }
            }
        }
        apns_json = json.dumps(apns)
        gcm_json = json.dumps(gcm)
        sns.publish(
            TargetArn=endpoint_arn,
            MessageStructure="json",
            Message=json.dumps({
                "default": str(body),
                "APNS": apns_json,
                "APNS_SANDBOX": apns_json,
                "GCM": gcm_json,
            }),
        )
        return True
    except Exception as exc:
        print(f"Push notification failed for {user_id}: {exc}")
        return False


def _user_strikes(user_id):
    items = []
    last_key = None
    while True:
        kwargs = {
            "IndexName": "userId-createdAt-index",
            "KeyConditionExpression": Key("userId").eq(str(user_id)),
            "ScanIndexForward": False,
        }
        if last_key:
            kwargs["ExclusiveStartKey"] = last_key
        res = mod_tbl.query(**kwargs)
        items.extend(res.get("Items", []))
        last_key = res.get("LastEvaluatedKey")
        if not last_key:
            break
    active = sum(1 for x in items if x.get("strikeActive", True))
    return active, len(items), items


def _latest_landmark_log(landmark_id):
    res = mod_tbl.query(
        IndexName="landmarkId-createdAt-index",
        KeyConditionExpression=Key("landmarkId").eq(str(landmark_id)),
        ScanIndexForward=False,
        Limit=1,
    )
    items = res.get("Items", [])
    return items[0] if items else None


def _fetch_sample_frame_b64(archive_prefix):
    if not archive_prefix:
        return None, None
    try:
        resp = s3.list_objects_v2(Bucket=MODELS_BUCKET, Prefix=archive_prefix, MaxKeys=25)
        for obj in resp.get("Contents", []):
            key = obj.get("Key", "")
            size = int(obj.get("Size", 0))
            if size <= 0 or size > 1900000:
                continue
            low = key.lower()
            if not (low.endswith(".jpg") or low.endswith(".jpeg") or low.endswith(".png")):
                continue
            raw = s3.get_object(Bucket=MODELS_BUCKET, Key=key)["Body"].read()
            if raw.startswith(b"\xff\xd8\xff"):
                return base64.b64encode(raw).decode("ascii"), "image/jpeg"
            if raw.startswith(b"\x89PNG\r\n\x1a\n"):
                return base64.b64encode(raw).decode("ascii"), "image/png"
    except Exception as exc:
        print(f"Sample frame fetch skipped for {archive_prefix}: {exc}")
    return None, None


def _copy_s3_prefix(src_prefix, dst_prefix):
    paginator = s3.get_paginator("list_objects_v2")
    dst_base = dst_prefix.rstrip("/") + "/"
    existing = set()
    for page in paginator.paginate(Bucket=MODELS_BUCKET, Prefix=dst_base):
        for obj in page.get("Contents", []):
            existing.add(obj["Key"])

    tasks = []
    skipped = 0
    for page in paginator.paginate(Bucket=MODELS_BUCKET, Prefix=src_prefix):
        for obj in page.get("Contents", []):
            src_key = obj["Key"]
            if src_key.endswith("/"):
                continue
            rel = src_key[len(src_prefix):].lstrip("/")
            if not rel:
                continue
            dst_key = dst_base + rel
            if dst_key in existing:
                skipped += 1
                continue
            tasks.append((src_key, dst_key))

    if not tasks:
        return skipped

    def _copy_one(pair):
        src_key, dst_key = pair
        s3.copy_object(
            Bucket=MODELS_BUCKET,
            CopySource={"Bucket": MODELS_BUCKET, "Key": src_key},
            Key=dst_key,
        )
        return 1

    with ThreadPoolExecutor(max_workers=32) as pool:
        copied = sum(pool.map(_copy_one, tasks))
    return copied + skipped


def _refund_one_token(user_id, landmark_id, at):
    raw_item = ddb_client.get_item(
        TableName=USERS_TABLE,
        Key={"user_id": {"S": str(user_id)}},
        ConsistentRead=True,
    ).get("Item")
    if not raw_item:
        return False, "user_not_found"
    user = token_wallet.decode(raw_item)
    if token_wallet.enabled(user):
        paid, trial = token_wallet.access(user, at)
        if trial and not paid and int(user.get("tokenTrialUntil", 0)) > at:
            alloc = ("trial", 1, int(user["tokenTrialUntil"]), f"moderation_refund:{landmark_id}")
        else:
            alloc = ("purchased", 1, 0, f"moderation_refund:{landmark_id}")
        new_vals = token_wallet.add(user, f"moderation_refund:{landmark_id}", [alloc], at)
        action = token_wallet.update_action(USERS_TABLE, user, new_vals)
        ddb_client.transact_write_items(TransactItems=[action])
        return True, alloc[0]
    ddb_client.update_item(
        TableName=USERS_TABLE,
        Key={"user_id": {"S": str(user_id)}},
        UpdateExpression="ADD tokenBalance :one",
        ConditionExpression="attribute_exists(user_id) AND attribute_not_exists(tokenWalletVersion)",
        ExpressionAttributeValues={":one": {"N": "1"}},
    )
    return True, "legacy"


def _handle_user_appeal(event):
    identity, err = _get_identity(event)
    if err:
        return err

    landmark_id = str((event.get("pathParameters") or {}).get("landmarkId") or "").strip()
    if not landmark_id:
        return _resp(400, {"error": "landmarkId is required."})

    try:
        body = _parse_body(event)
    except Exception as exc:
        return _resp(400, {"error": str(exc)})

    appeal_msg = str(body.get("message") or body.get("appealMessage") or "").strip()
    if len(appeal_msg) < 5:
        return _resp(400, {"error": "Please enter a brief explanation for your review request."})
    if len(appeal_msg) > 2000:
        return _resp(400, {"error": "Review message must be 2,000 characters or fewer."})

    landmark = landmarks_tbl.get_item(Key={"landmarkId": landmark_id}, ConsistentRead=True).get("Item")
    if not landmark:
        return _resp(404, {"error": "Landmark not found."})
    if str(landmark.get("ownerUserId") or "") != identity["userId"]:
        return _resp(403, {"error": "You do not own this landmark."})

    status = str(landmark.get("status") or "").strip().upper()
    if status == "APPEAL_PENDING":
        return _resp(409, {
            "error": "A manual review request is already pending for this landmark.",
            "ticketId": landmark.get("appealTicketId", ""),
        })
    if status != "REJECTED":
        return _resp(409, {"error": "Only rejected landmarks can be submitted for manual review."})
    if str(landmark.get("appealStatus") or "").strip().upper() == "DENIED":
        return _resp(409, {
            "error": "A manual review has already been completed for this landmark. For further help, email looksee.support@informationoutpost.com or open Help & Support in Settings."
        })

    now_ts = _now()
    active_strikes, total_strikes, _ = _user_strikes(identity["userId"])
    latest_log = _latest_landmark_log(landmark_id)
    archive_prefix = str(landmark.get("moderationArchivePrefix") or (latest_log or {}).get("archivePrefix") or "")
    label = str(landmark.get("displayName") or landmark.get("label") or "Untitled Landmark")
    reason = str(landmark.get("rejectionReason") or (latest_log or {}).get("rejectionReason") or "Not specified")
    category = str(landmark.get("rejectionCategory") or (latest_log or {}).get("rejectionCategory") or "UNSPECIFIED")
    lat = landmark.get("latitude", "N/A")
    lng = landmark.get("longitude", "N/A")
    token_hold = str(landmark.get("tokenHoldStatus") or "HELD")

    frame_b64, frame_mime = _fetch_sample_frame_b64(archive_prefix)

    competing_block = ""
    dup_id = str(landmark.get("duplicateOfLandmarkId") or (latest_log or {}).get("duplicateOfLandmarkId") or "").strip()
    if dup_id:
        comp_item = {}
        try:
            comp_item = landmarks_tbl.get_item(Key={"landmarkId": dup_id}).get("Item") or {}
        except Exception:
            comp_item = {}
        comp_label = str(
            comp_item.get("displayName") or comp_item.get("label")
            or landmark.get("duplicateOfLabel") or (latest_log or {}).get("duplicateOfLabel") or "Unknown"
        )
        comp_status = str(comp_item.get("status") or "UNKNOWN")
        comp_owner_id = str(
            comp_item.get("ownerUserId") or comp_item.get("userId")
            or landmark.get("duplicateOfOwnerUserId") or (latest_log or {}).get("duplicateOfOwnerUserId") or ""
        )
        comp_owner_email = str(
            comp_item.get("userEmail")
            or landmark.get("duplicateOfOwnerEmail") or (latest_log or {}).get("duplicateOfOwnerEmail") or ""
        )
        if not comp_owner_email and comp_owner_id:
            try:
                u_tbl = globals().get("users_tbl") or boto3.resource("dynamodb", region_name=REGION).Table(
                    os.environ.get("USERS_TABLE", "LookSeeUsers")
                )
                u_item = u_tbl.get_item(Key={"userId": comp_owner_id}).get("Item") or {}
                comp_owner_email = str(u_item.get("email") or u_item.get("userEmail") or "")
            except Exception as exc:
                print(f"Competing owner email lookup failed for {comp_owner_id}: {exc}")
        comp_dist = str(landmark.get("duplicateDistanceMeters") or (latest_log or {}).get("duplicateDistanceMeters") or "")
        comp_conf = str(landmark.get("duplicateConfidence") or (latest_log or {}).get("duplicateConfidence") or "")
        extra_match = f" ({comp_dist}m, conf={comp_conf})" if (comp_dist or comp_conf) else ""
        competing_block = (
            f"\n**Competing Landmark:** {comp_label}{extra_match}\n"
            f"**Competing Landmark ID:** {dup_id}\n"
            f"**Competing Landmark Status:** {comp_status}\n"
            f"**Competing Owner User ID:** {comp_owner_id or 'Unknown'}\n"
            f"**Competing Owner Email:** {comp_owner_email or 'Unknown'}\n"
        )

    description = (
        f"**Landmark:** {label}\n"
        f"**Landmark ID:** {landmark_id}\n"
        f"**Owner User ID:** {identity['userId']}\n"
        f"**Owner Email:** {identity['email'] or landmark.get('userEmail', 'Unknown')}\n"
        f"**Repeat-Offender History:** {active_strikes} active strike(s) / {total_strikes} total rejection(s)\n"
        f"**GPS:** {lat}, {lng}\n"
        f"**Rejection Category:** {category}\n"
        f"**Original Rejection Reason:** {reason}\n"
        f"**Token Status:** {token_hold}\n"
        f"**Archive S3 Path:** s3://{MODELS_BUCKET}/{archive_prefix or '(none)'}\n"
        f"{competing_block}\n"
        f"**User Appeal / Feedback:**\n{appeal_msg}"
    )

    jira_payload = {
        "category": "Landmark Appeal",
        "severity": "High" if active_strikes >= 2 else "Medium",
        "title": f"{label} ({landmark_id[:8]})",
        "description": description,
        "email": identity["email"] or str(landmark.get("userEmail") or ""),
    }
    if frame_b64 and frame_mime:
        jira_payload["screenshotBase64"] = frame_b64
        jira_payload["screenshotMimeType"] = frame_mime

    ticket_id = ""
    try:
        invoke_res = lam.invoke(
            FunctionName=JIRA_FN,
            InvocationType="RequestResponse",
            Payload=json.dumps({
                "httpMethod": "POST",
                "body": json.dumps(jira_payload),
            }).encode("utf-8"),
        )
        raw_out = json.loads(invoke_res["Payload"].read().decode("utf-8"))
        out_body = json.loads(raw_out.get("body", "{}")) if isinstance(raw_out.get("body"), str) else {}
        if int(raw_out.get("statusCode", 500)) >= 300:
            raise RuntimeError(out_body.get("error") or "Jira support invocation failed")
        ticket_id = str(out_body.get("issueId") or "")
    except Exception as exc:
        print(f"Jira appeal ticket failed for {landmark_id}: {exc}")
        return _resp(502, {"error": "Could not submit your review request right now. Please try again shortly."})

    try:
        landmarks_tbl.update_item(
            Key={"landmarkId": landmark_id},
            UpdateExpression=(
                "SET #st = :ap, appealStatus = :ps, appealMessage = :am, "
                "appealTicketId = :tid, appealSubmittedAt = :at, updatedAt = :u"
            ),
            ConditionExpression="#st = :rej",
            ExpressionAttributeNames={"#st": "status"},
            ExpressionAttributeValues={
                ":ap": "APPEAL_PENDING",
                ":ps": "PENDING",
                ":am": appeal_msg,
                ":tid": ticket_id,
                ":at": now_ts,
                ":u": str(now_ts),
                ":rej": "REJECTED",
            },
        )
    except ClientError as exc:
        if exc.response["Error"]["Code"] == "ConditionalCheckFailedException":
            return _resp(409, {"error": "Landmark status changed while submitting your appeal."})
        raise

    if latest_log and latest_log.get("moderationId"):
        mod_tbl.update_item(
            Key={"moderationId": latest_log["moderationId"]},
            UpdateExpression="SET appealStatus = :ps, appealMessage = :am, appealTicketId = :tid, appealSubmittedAt = :at",
            ExpressionAttributeValues={
                ":ps": "PENDING",
                ":am": appeal_msg,
                ":tid": ticket_id,
                ":at": now_ts,
            },
        )

    return _resp(200, {
        "ok": True,
        "landmarkId": landmark_id,
        "status": "APPEAL_PENDING",
        "appealStatus": "PENDING",
        "ticketId": ticket_id,
        "tokenHoldStatus": token_hold,
        "message": "Your manual review request has been submitted. Your token remains on hold while our team reviews it.",
    })


def _admin_reject(event):
    landmark_id = str(event.get("landmarkId") or "").strip()
    reason = str(event.get("reason") or "").strip()
    category = str(event.get("category") or "MANUAL_REMOVAL").strip().upper()
    actor = str(event.get("actor") or "admin").strip()
    archive_prefix = str(event.get("archivePrefix") or "").strip()
    dup_info = event.get("duplicateInfo") if isinstance(event.get("duplicateInfo"), dict) else {}
    dup_of_id = str(dup_info.get("duplicateOfLandmarkId") or "").strip()
    dup_of_label = str(dup_info.get("duplicateOfLabel") or "").strip()
    dup_of_owner_id = str(dup_info.get("duplicateOfOwnerUserId") or "").strip()
    dup_of_owner_email = str(dup_info.get("duplicateOfOwnerEmail") or "").strip()
    dup_dist = dup_info.get("duplicateDistanceMeters")
    dup_conf = dup_info.get("duplicateConfidence")
    if not landmark_id or not reason:
        return {"ok": False, "error": "landmarkId and reason are required"}

    landmark = landmarks_tbl.get_item(Key={"landmarkId": landmark_id}, ConsistentRead=True).get("Item")
    if not landmark:
        return {"ok": False, "error": "Landmark not found"}

    now_ts = _now()
    prev_status = str(landmark.get("status") or "PREPARING_DATA").strip().upper()
    was_trained = bool(landmark.get("isTrained")) or prev_status == "ACTIVE"
    owner_id = str(landmark.get("ownerUserId") or landmark.get("userId") or "")
    email = str(landmark.get("userEmail") or "")
    label = str(landmark.get("displayName") or landmark.get("label") or "your landmark")

    if not archive_prefix:
        archive_prefix = str(landmark.get("moderationArchivePrefix") or f"moderation-archive/{landmark_id}/")

    mod_id = f"MOD#{landmark_id}#{now_ts}#{uuid.uuid4().hex[:6]}"
    dup_set = ""
    dup_vals = {}
    dup_log_fields = {}
    if dup_of_id:
        dup_set = (
            ", duplicateOfLandmarkId = :doid, duplicateOfLabel = :dolbl, "
            "duplicateOfOwnerUserId = :dooid, duplicateOfOwnerEmail = :doem, "
            "duplicateDistanceMeters = :ddist, duplicateConfidence = :dconf"
        )
        dup_vals = {
            ":doid": dup_of_id,
            ":dolbl": dup_of_label,
            ":dooid": dup_of_owner_id,
            ":doem": dup_of_owner_email,
            ":ddist": str(dup_dist) if dup_dist is not None else "",
            ":dconf": str(dup_conf) if dup_conf is not None else "",
        }
        dup_log_fields = {
            "duplicateOfLandmarkId": dup_of_id,
            "duplicateOfLabel": dup_of_label,
            "duplicateOfOwnerUserId": dup_of_owner_id,
            "duplicateOfOwnerEmail": dup_of_owner_email,
            "duplicateDistanceMeters": str(dup_dist) if dup_dist is not None else "",
            "duplicateConfidence": str(dup_conf) if dup_conf is not None else "",
        }

    landmarks_tbl.update_item(
        Key={"landmarkId": landmark_id},
        UpdateExpression=(
            "SET #st = :rej, isActive = :no, isVisibleOnMap = :no, isProcessing = :no, "
            "rejectionReason = :rr, rejectionCategory = :rc, rejectedAt = :at, "
            "previousStatusBeforeRejection = :prev, wasTrainedBeforeRejection = :wt, "
            "moderationArchivePrefix = :ap, latestModerationId = :mid, "
            "tokenHoldStatus = :hold, appealStatus = :none, updatedAt = :u" + dup_set
        ),
        ExpressionAttributeNames={"#st": "status"},
        ExpressionAttributeValues={
            ":rej": "REJECTED",
            ":no": False,
            ":rr": reason,
            ":rc": category,
            ":at": now_ts,
            ":prev": prev_status,
            ":wt": was_trained,
            ":ap": archive_prefix,
            ":mid": mod_id,
            ":hold": "HELD",
            ":none": "NONE",
            ":u": str(now_ts),
            **dup_vals,
        },
    )

    mod_item = {
        "moderationId": mod_id,
        "landmarkId": landmark_id,
        "userId": owner_id or "UNKNOWN",
        "userEmail": email,
        "emailHash": _hash_email(email),
        "label": label,
        "source": "ADMIN" if actor != "AI_PIPELINE" else "AI_PIPELINE",
        "actor": actor,
        "rejectionCategory": category,
        "rejectionReason": reason,
        "archivePrefix": archive_prefix,
        "previousStatus": prev_status,
        "wasTrained": was_trained,
        "strikeActive": True,
        "appealStatus": "NONE",
        "tokenHoldStatus": "HELD",
        "createdAt": now_ts,
    }
    mod_item.update(dup_log_fields)
    mod_tbl.put_item(Item=mod_item)

    active_strikes, _, _ = _user_strikes(owner_id) if owner_id else (0, 0, [])
    pushed = _send_push(
        owner_id,
        "Landmark Rejected",
        f"'{label}' was not approved: {reason} Your token is on hold—tap to review or appeal.",
        {"notificationType": "LANDMARK_REJECTED", "landmarkId": landmark_id},
    )
    return {
        "ok": True,
        "moderationId": mod_id,
        "landmarkId": landmark_id,
        "status": "REJECTED",
        "activeStrikes": active_strikes,
        "pushSent": pushed,
    }


def _admin_approve_restore(event):
    landmark_id = str(event.get("landmarkId") or "").strip()
    admin_note = str(event.get("adminNote") or "Approved after manual review.").strip()
    if not landmark_id:
        return {"ok": False, "error": "landmarkId is required"}

    landmark = landmarks_tbl.get_item(Key={"landmarkId": landmark_id}, ConsistentRead=True).get("Item")
    if not landmark:
        return {"ok": False, "error": "Landmark not found"}

    now_ts = _now()
    owner_id = str(landmark.get("ownerUserId") or landmark.get("userId") or "")
    label = str(landmark.get("displayName") or landmark.get("label") or "your landmark")
    raw_label = str(landmark.get("label") or label)
    was_trained = bool(landmark.get("wasTrainedBeforeRejection"))
    archive_prefix = str(landmark.get("moderationArchivePrefix") or f"moderation-archive/{landmark_id}/")
    class_name = str(landmark.get("datasetClassName") or "").strip() or _sanitize_class_name(raw_label, landmark_id)
    folder_name = f"{landmark_id}_{class_name}"

    restored_files = 0
    queued_sqs = False
    clean_prefix = f"clean-frames/{folder_name}/"
    required_frames = int(landmark.get("requiredFrames") or 1500)
    force_train = bool(landmark.get("forceTrainEnabled"))
    extra_set = ""
    extra_vals = {}
    if was_trained:
        next_status = "ACTIVE"
    else:
        restored_files = _copy_s3_prefix(archive_prefix, clean_prefix)
        total_frames = 0
        paginator = s3.get_paginator("list_objects_v2")
        for page in paginator.paginate(Bucket=MODELS_BUCKET, Prefix=clean_prefix):
            for obj in page.get("Contents", []):
                if obj["Key"].lower().endswith((".jpg", ".jpeg", ".png")):
                    total_frames += 1
        extra_set = ", cleanFrameCount = :cfc, requiredFrames = :rf, secondsNeeded = :sn"
        if total_frames >= required_frames or force_train:
            next_status = "PREPARING_DATA"
            extra_vals = {":cfc": total_frames, ":rf": required_frames, ":sn": 0}
            if total_frames > 0 and QUEUE_URL:
                sqs.send_message(
                    QueueUrl=QUEUE_URL,
                    MessageBody=json.dumps({
                        "folder_name": folder_name,
                        "landmarkId": landmark_id,
                        "submissionId": str(landmark.get("lastSubmissionId") or landmark_id),
                    }),
                )
                queued_sqs = True
        else:
            next_status = "NEEDS_MORE_MEDIA"
            sec_needed = math.ceil(max(0, required_frames - total_frames) / 30.0)
            extra_vals = {":cfc": total_frames, ":rf": required_frames, ":sn": sec_needed}

    landmarks_tbl.update_item(
        Key={"landmarkId": landmark_id},
        UpdateExpression=(
            "SET #st = :ns, isActive = :yes, isVisibleOnMap = :yes, "
            "appealStatus = :app, tokenHoldStatus = :rel, moderationResolutionNote = :note, "
            "updatedAt = :u" + extra_set + " REMOVE rejectionReason, rejectionCategory"
        ),
        ExpressionAttributeNames={"#st": "status"},
        ExpressionAttributeValues={
            ":ns": next_status,
            ":yes": True,
            ":app": "APPROVED",
            ":rel": "RELEASED_RESTORED",
            ":note": admin_note,
            ":u": str(now_ts),
            **extra_vals,
        },
    )

    latest = _latest_landmark_log(landmark_id)
    if latest and latest.get("moderationId"):
        mod_tbl.update_item(
            Key={"moderationId": latest["moderationId"]},
            UpdateExpression=(
                "SET strikeActive = :no, appealStatus = :app, resolution = :res, "
                "adminNote = :note, resolvedAt = :at, tokenHoldStatus = :rel"
            ),
            ExpressionAttributeValues={
                ":no": False,
                ":app": "APPROVED",
                ":res": "APPROVED_RESTORED",
                ":note": admin_note,
                ":at": now_ts,
                ":rel": "RELEASED_RESTORED",
            },
        )

    pushed = _send_push(
        owner_id,
        "Appeal Approved",
        f"'{label}' has been restored at no extra token cost.",
        {"notificationType": "APPEAL_APPROVED", "landmarkId": landmark_id},
    )
    return {
        "ok": True,
        "landmarkId": landmark_id,
        "status": next_status,
        "restoredFiles": restored_files,
        "queuedAutoLabel": queued_sqs,
        "pushSent": pushed,
    }


def _admin_uphold(event):
    landmark_id = str(event.get("landmarkId") or "").strip()
    admin_note = str(event.get("adminNote") or "").strip()
    refund_token = bool(event.get("refundToken", False))
    if not landmark_id:
        return {"ok": False, "error": "landmarkId is required"}

    landmark = landmarks_tbl.get_item(Key={"landmarkId": landmark_id}, ConsistentRead=True).get("Item")
    if not landmark:
        return {"ok": False, "error": "Landmark not found"}

    now_ts = _now()
    owner_id = str(landmark.get("ownerUserId") or landmark.get("userId") or "")
    label = str(landmark.get("displayName") or landmark.get("label") or "your landmark")
    already_refunded = str(landmark.get("tokenHoldStatus") or "") == "REFUNDED"

    refund_result = "skipped"
    token_status = "REFUNDED" if already_refunded else "FORFEITED"
    if refund_token and not already_refunded and owner_id:
        ok, kind = _refund_one_token(owner_id, landmark_id, now_ts)
        if ok:
            token_status = "REFUNDED"
            refund_result = f"refunded:{kind}"

    final_reason = admin_note or str(landmark.get("rejectionReason") or "Rejection upheld after manual review.")
    landmarks_tbl.update_item(
        Key={"landmarkId": landmark_id},
        UpdateExpression=(
            "SET #st = :rej, isActive = :no, isVisibleOnMap = :no, "
            "appealStatus = :den, rejectionReason = :rr, tokenHoldStatus = :ts, "
            "moderationResolutionNote = :rr, updatedAt = :u"
        ),
        ExpressionAttributeNames={"#st": "status"},
        ExpressionAttributeValues={
            ":rej": "REJECTED",
            ":no": False,
            ":den": "DENIED",
            ":rr": final_reason,
            ":ts": token_status,
            ":u": str(now_ts),
        },
    )

    latest = _latest_landmark_log(landmark_id)
    if latest and latest.get("moderationId"):
        mod_tbl.update_item(
            Key={"moderationId": latest["moderationId"]},
            UpdateExpression=(
                "SET appealStatus = :den, resolution = :res, adminNote = :note, "
                "resolvedAt = :at, tokenHoldStatus = :ts"
            ),
            ExpressionAttributeValues={
                ":den": "DENIED",
                ":res": "UPHELD",
                ":note": final_reason,
                ":at": now_ts,
                ":ts": token_status,
            },
        )

    token_copy = " Your token has been refunded." if token_status == "REFUNDED" else ""
    pushed = _send_push(
        owner_id,
        "Review Decision",
        f"'{label}' remains rejected: {final_reason}{token_copy}",
        {"notificationType": "APPEAL_DENIED", "landmarkId": landmark_id},
    )
    return {
        "ok": True,
        "landmarkId": landmark_id,
        "status": "REJECTED",
        "appealStatus": "DENIED",
        "tokenHoldStatus": token_status,
        "refundDetail": refund_result,
        "pushSent": pushed,
    }




def _extract_landmark_id(body):
    explicit = str(body.get("landmarkId") or "").strip()
    if explicit:
        return explicit
    blob = "\n".join([
        str(body.get("description") or ""),
        str(body.get("summary") or ""),
        str((body.get("issue") or {}).get("fields", {}).get("description") or ""),
        str((body.get("issue") or {}).get("fields", {}).get("summary") or ""),
    ])
    m = re.search(r"(?<!Competing )Landmark ID:\**\s*([A-Za-z0-9_-]{6,128})", blob, flags=re.IGNORECASE)
    if m:
        return m.group(1).strip()
    m2 = re.search(r"\b(landmark_[A-Za-z0-9_-]{4,64})\b", blob)
    return m2.group(1).strip() if m2 else ""


def _extract_competing_landmark_id(body):
    explicit = str(body.get("competingLandmarkId") or body.get("targetLandmarkId") or "").strip()
    if explicit:
        return explicit
    blob = "\n".join([
        str(body.get("description") or ""),
        str(body.get("summary") or ""),
        str((body.get("issue") or {}).get("fields", {}).get("description") or ""),
        str((body.get("issue") or {}).get("fields", {}).get("summary") or ""),
    ])
    m = re.search(r"Competing Landmark ID:\**\s*([A-Za-z0-9_-]{6,128})", blob, flags=re.IGNORECASE)
    return m.group(1).strip() if m else ""


def _handle_jira_webhook(event):
    expected = os.environ.get("JIRA_WEBHOOK_SECRET", "").strip()
    if not expected:
        return _resp(503, {"error": "Jira webhook secret is not configured."})

    headers = {str(k).lower(): str(v) for k, v in (event.get("headers") or {}).items()}
    supplied = headers.get("x-looksee-webhook-secret", "").strip()
    if not supplied or not hmac.compare_digest(supplied, expected):
        return _resp(401, {"error": "Unauthorized webhook request."})

    try:
        body = _parse_body(event)
    except Exception as exc:
        return _resp(400, {"error": str(exc)})

    raw_action = str(body.get("action") or body.get("decision") or "").strip().upper()
    action_map = {
        "APPROVE": "APPROVE_RESTORE",
        "APPROVE_RESTORE": "APPROVE_RESTORE",
        "RESTORE": "APPROVE_RESTORE",
        "UPHOLD_REFUND": "UPHOLD_REFUND",
        "REFUND": "UPHOLD_REFUND",
        "DENY_REFUND": "UPHOLD_REFUND",
        "UPHOLD_FORFEIT": "UPHOLD_FORFEIT",
        "FORFEIT": "UPHOLD_FORFEIT",
        "DENY": "UPHOLD_FORFEIT",
        "UPHOLD": "UPHOLD_FORFEIT",
        "TAKE_DOWN": "TAKE_DOWN",
        "TAKEDOWN": "TAKE_DOWN",
        "SUSPEND": "TAKE_DOWN",
        "REMOVE": "TAKE_DOWN",
        "HIDE": "TAKE_DOWN",
    }
    action = action_map.get(raw_action)
    if not action:
        return _resp(400, {"error": f"Unsupported action '{raw_action}'. Use APPROVE_RESTORE, UPHOLD_REFUND, UPHOLD_FORFEIT, or TAKE_DOWN."})

    landmark_id = _extract_landmark_id(body)
    competing_id = _extract_competing_landmark_id(body)
    if not landmark_id and not competing_id:
        return _resp(400, {"error": "Could not determine landmarkId from webhook payload or Jira description."})

    admin_note = str(body.get("adminNote") or body.get("comment") or "").strip()
    if action == "TAKE_DOWN":
        if competing_id:
            target_id = competing_id
            target_mode = "COMPETING_LANDMARK"
            category = "OWNERSHIP_DISPUTE"
            reason = admin_note or "Removed after ownership/duplicate review."
        else:
            target_id = landmark_id
            target_mode = "REPORTED_LANDMARK"
            category = "REPORT_TAKEDOWN"
            reason = admin_note or "Removed after manual review of a user report."
            existing = landmarks_tbl.get_item(Key={"landmarkId": target_id}, ConsistentRead=True).get("Item")
            if not existing:
                return _resp(400, {"ok": False, "error": f"Landmark {target_id} not found."})
            cur_st = str(existing.get("status") or "").strip().upper()
            if cur_st in ("REJECTED", "APPEAL_PENDING"):
                return _resp(400, {
                    "ok": False,
                    "error": f"Landmark {target_id} is already {cur_st}. Use Deny + Refund/Forfeit on appeal tickets.",
                })
        res = _admin_reject({
            "landmarkId": target_id,
            "reason": reason,
            "category": category,
            "actor": "JIRA_ADMIN",
        })
        if isinstance(res, dict):
            res["targetMode"] = target_mode
    elif action == "APPROVE_RESTORE":
        res = _admin_approve_restore({
            "landmarkId": landmark_id,
            "adminNote": admin_note or "Approved after manual review.",
        })
    elif action == "UPHOLD_REFUND":
        res = _admin_uphold({
            "landmarkId": landmark_id,
            "adminNote": admin_note or "Rejection upheld after manual review.",
            "refundToken": True,
        })
    else:
        res = _admin_uphold({
            "landmarkId": landmark_id,
            "adminNote": admin_note or "Rejection upheld after manual review.",
            "refundToken": False,
        })

    return _resp(200 if res.get("ok") else 400, res)


def lambda_handler(event, context):
    if not isinstance(event, dict):
        return _resp(400, {"error": "Invalid request"})

    if "requestContext" in event or "httpMethod" in event:
        method = ((event.get("requestContext") or {}).get("http") or {}).get("method") or event.get("httpMethod") or ""
        if method.upper() == "OPTIONS":
            return _resp(200, {"ok": True})
        if method.upper() == "POST":
            raw_path = str(event.get("rawPath") or event.get("path") or "").rstrip("/")
            if raw_path.endswith("/moderation/jira-webhook"):
                return _handle_jira_webhook(event)
            return _handle_user_appeal(event)
        return _resp(405, {"error": "Method not allowed"})

    action = str(event.get("adminAction") or "").strip().upper()
    if action == "REJECT":
        return _admin_reject(event)
    if action == "APPROVE_RESTORE":
        return _admin_approve_restore(event)
    if action == "UPHOLD_REJECTION":
        return _admin_uphold(event)
    if action == "USER_HISTORY":
        uid = str(event.get("userId") or "").strip()
        if not uid:
            return {"ok": False, "error": "userId is required"}
        active, total, records = _user_strikes(uid)
        return json.loads(json.dumps({"ok": True, "userId": uid, "activeStrikes": active, "totalRejections": total, "records": records}, cls=DecimalEncoder))
    return {"ok": False, "error": f"Unknown adminAction: {action}"}
