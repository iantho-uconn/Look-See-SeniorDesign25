import cv2
import os
import boto3
import numpy as np
import urllib.parse
import json
import decimal
import uuid
import math
import time
import re

from boto3.dynamodb.types import TypeSerializer
from botocore.config import Config
from concurrent.futures import ThreadPoolExecutor
from botocore.exceptions import ClientError


class DecimalEncoder(json.JSONEncoder):
    def default(self, obj):
        if isinstance(obj, decimal.Decimal):
            return float(obj)
        return super(DecimalEncoder, self).default(obj)


s3_client = boto3.client("s3", config=Config(max_pool_connections=64))
dynamodb = boto3.resource("dynamodb")
sqs_client = boto3.client("sqs")
sns_client = boto3.client("sns", region_name=os.environ.get("AWS_REGION", "us-east-1"))
bedrock_client = boto3.client("bedrock-runtime", region_name=os.environ.get("AWS_REGION", "us-east-1"))
moderation_bedrock_client = boto3.client(
    "bedrock-runtime",
    region_name=os.environ.get("AWS_REGION", "us-east-1"),
    config=Config(connect_timeout=5, read_timeout=25, retries={"max_attempts": 1}),
)
lambda_client = boto3.client("lambda", region_name=os.environ.get("AWS_REGION", "us-east-1"))

QUEUE_URL = os.environ.get("QUEUE_URL")
DELETIONS_TABLE = os.environ.get("DELETIONS_TABLE", "LookSeeLandmarkDeletions")
LANDMARKS_TABLE = os.environ.get("LANDMARKS_TABLE", "LookSeeLandmarks")
SUBMISSIONS_TABLE = os.environ.get("TABLE_NAME", "LookSeeSubmissions")
USERS_TABLE = os.environ.get("USERS_TABLE", "LookSeeUsers")
OUTPUT_BUCKET = os.environ.get("OUTPUT_BUCKET", "looksee-models")
ddb_client = boto3.client("dynamodb")
_serializer = TypeSerializer()


def _sanitize_dataset_class_name(label, fallback="Unknown"):
    cleaned = (
        str(label or "")
        .strip()
        .replace("/", "_")
        .replace("\\", "_")
        .replace(" ", "_")
    )
    return cleaned or fallback


def send_push_notification(user_id, title, body, custom_data=None):
    """Looks up the user's pushEndpointArn in LookSeeUsers and fires an APNs or FCM notification via SNS."""
    if not user_id:
        print("Cannot send push notification: user_id is missing.")
        return
    try:
        user_item = dynamodb.Table(USERS_TABLE).get_item(Key={"user_id": str(user_id)}).get("Item")
        if not user_item:
            print(f"No user record found in {USERS_TABLE} for user_id={user_id}")
            return

        endpoint_arn = user_item.get("pushEndpointArn")
        if not endpoint_arn:
            print(f"User {user_id} does not have a registered pushEndpointArn yet.")
            return

        apns_payload = {
            "aps": {
                "alert": {
                    "title": title,
                    "body": body,
                },
                "sound": "default",
            }
        }
        if custom_data:
            apns_payload.update(custom_data)

        fcm_data = {"title": str(title), "body": str(body)}
        if custom_data:
            for k, v in custom_data.items():
                if v is not None:
                    fcm_data[str(k)] = str(v)

        gcm_payload = {
            "fcmV1Message": {
                "message": {
                    "notification": {
                        "title": str(title),
                        "body": str(body),
                    },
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

        apns_json = json.dumps(apns_payload)
        gcm_json = json.dumps(gcm_payload)
        sns_client.publish(
            TargetArn=endpoint_arn,
            MessageStructure="json",
            Message=json.dumps({
                "default": str(body),
                "APNS": apns_json,
                "APNS_SANDBOX": apns_json,
                "GCM": gcm_json,
            }),
        )
        print(f"Sent push notification to user {user_id}: {title}")
    except Exception as e:
        print(f"Failed to send push notification to {user_id}: {e}")


class ProcessingStopped(Exception):
    pass


class ProcessingGuard:
    def __init__(self, submission_id, bucket, key):
        self.submission_id, self.bucket, self.key = submission_id, bucket, key
        self.item = dynamodb.Table(SUBMISSIONS_TABLE).get_item(
            Key={"submissionId": submission_id}, ConsistentRead=True
        ).get("Item")
        if not self.item:
            raise ProcessingStopped("submission_missing")
        self.landmark_id = self.item.get("boundLandmarkId") or self.item.get("landmarkId")
        if not self.landmark_id:
            raise ProcessingStopped("landmark_binding_missing")
        if self.item.get("landmarkId") not in (None, self.landmark_id):
            raise ProcessingStopped("landmark_binding_mismatch")
        self.bucket_field = "sourceBucket" if self.item.get("sourceBucket") else "bucket"
        if self.item.get(self.bucket_field) != bucket or self.item.get("s3Key") != key:
            raise ProcessingStopped("source_binding_mismatch")
        self.binding_field = "boundLandmarkId" if self.item.get("boundLandmarkId") else "landmarkId"
        self.landmark_item = None
        self.check(wait_for_new_landmark=True)

    def check(self, wait_for_new_landmark=False):
        marker = dynamodb.Table(DELETIONS_TABLE).get_item(
            Key={"landmarkId": self.landmark_id}, ConsistentRead=True
        ).get("Item")
        if marker is not None:
            raise ProcessingStopped("deletion_requested")

        landmark = dynamodb.Table(LANDMARKS_TABLE).get_item(
            Key={"landmarkId": self.landmark_id}, ConsistentRead=True
        ).get("Item")

        # Handle S3 event firing a split second before /submissions/complete commits the new landmark
        if not landmark and wait_for_new_landmark:
            for delay_secs in (1, 2, 3):
                current_sub = dynamodb.Table(SUBMISSIONS_TABLE).get_item(
                    Key={"submissionId": self.submission_id}, ConsistentRead=True
                ).get("Item") or {}
                if str(current_sub.get("status", "")).upper() != "INITIATED":
                    break
                time.sleep(delay_secs)
                landmark = dynamodb.Table(LANDMARKS_TABLE).get_item(
                    Key={"landmarkId": self.landmark_id}, ConsistentRead=True
                ).get("Item")
                if landmark:
                    break
            if not landmark:
                current_sub = dynamodb.Table(SUBMISSIONS_TABLE).get_item(
                    Key={"submissionId": self.submission_id}, ConsistentRead=True
                ).get("Item") or {}
                if str(current_sub.get("status", "")).upper() == "INITIATED":
                    raise RuntimeError(
                        f"Landmark {self.landmark_id} not yet created; retrying after /submissions/complete."
                    )

        if not landmark:
            raise ProcessingStopped("landmark_missing")
        if "deletionStatus" in landmark or landmark.get("status") in ("DELETING", "DELETED"):
            raise ProcessingStopped("deletion_requested")
        if landmark.get("status") in ("REJECTED", "APPEAL_PENDING"):
            raise ProcessingStopped("moderation_blocked")
        self.landmark_item = landmark

        current = dynamodb.Table(SUBMISSIONS_TABLE).get_item(
            Key={"submissionId": self.submission_id}, ConsistentRead=True
        ).get("Item")
        if not current:
            raise ProcessingStopped("submission_missing")
        if (current.get(self.binding_field) != self.landmark_id or
                current.get(self.bucket_field) != self.bucket or current.get("s3Key") != self.key):
            raise ProcessingStopped("source_binding_changed")

    def update(
        self,
        landmark_expression,
        landmark_values,
        landmark_names=None,
        submission_expression=None,
        submission_values=None,
        submission_names=None,
    ):
        self.check()

        def av(data):
            return {k: _serializer.serialize(v) for k, v in data.items()}

        ln = dict(landmark_names or {})
        ln["#guardStatus"] = "status"
        lv = dict(landmark_values)
        lv.update({":guardDeleting": "DELETING", ":guardDeleted": "DELETED"})

        actions = [
            {
                "ConditionCheck": {
                    "TableName": DELETIONS_TABLE,
                    "Key": av({"landmarkId": self.landmark_id}),
                    "ConditionExpression": "attribute_not_exists(landmarkId)",
                }
            },
            {
                "Update": {
                    "TableName": LANDMARKS_TABLE,
                    "Key": av({"landmarkId": self.landmark_id}),
                    "UpdateExpression": landmark_expression,
                    "ConditionExpression": (
                        "attribute_exists(landmarkId) AND attribute_not_exists(deletionStatus) "
                        "AND (attribute_not_exists(#guardStatus) OR "
                        "(#guardStatus <> :guardDeleting AND #guardStatus <> :guardDeleted))"
                    ),
                    "ExpressionAttributeNames": ln,
                    "ExpressionAttributeValues": av(lv),
                }
            },
        ]

        if submission_expression:
            sn = dict(submission_names or {})
            sn.update({"#binding": self.binding_field, "#bucket": self.bucket_field})
            sv = dict(submission_values or {})
            sv.update({
                ":guardLandmark": self.landmark_id,
                ":guardBucket": self.bucket,
                ":guardKey": self.key,
            })
            actions.append({
                "Update": {
                    "TableName": SUBMISSIONS_TABLE,
                    "Key": av({"submissionId": self.submission_id}),
                    "UpdateExpression": submission_expression,
                    "ConditionExpression": (
                        "attribute_exists(submissionId) AND #binding = :guardLandmark "
                        "AND #bucket = :guardBucket AND s3Key = :guardKey"
                    ),
                    "ExpressionAttributeNames": sn,
                    "ExpressionAttributeValues": av(sv),
                }
            })
        else:
            actions.append({
                "ConditionCheck": {
                    "TableName": SUBMISSIONS_TABLE,
                    "Key": av({"submissionId": self.submission_id}),
                    "ConditionExpression": (
                        "attribute_exists(submissionId) AND #binding = :guardLandmark "
                        "AND #bucket = :guardBucket AND s3Key = :guardKey"
                    ),
                    "ExpressionAttributeNames": {
                        "#binding": self.binding_field,
                        "#bucket": self.bucket_field,
                    },
                    "ExpressionAttributeValues": av({
                        ":guardLandmark": self.landmark_id,
                        ":guardBucket": self.bucket,
                        ":guardKey": self.key,
                    }),
                }
            })

        try:
            ddb_client.transact_write_items(TransactItems=actions)
        except ClientError:
            self.check()
            raise


FRAME_SKIP = 1
SIMILARITY_THRESHOLD = 0.85
RESIZE_WIDTH = 640
TEMP_VIDEO_PATH = "/tmp/temp_video.mp4"
TEMP_FRAME_DIR = "/tmp/kept_frames"

orb = cv2.ORB_create(nfeatures=500)


def are_frames_similar(frame1, frame2, frame_index):
    gray1 = cv2.cvtColor(frame1, cv2.COLOR_BGR2GRAY)
    gray2 = cv2.cvtColor(frame2, cv2.COLOR_BGR2GRAY)

    if cv2.mean(cv2.absdiff(gray1, gray2))[0] < 5.0:
        print(f"  -> Frame {frame_index}: 100.0% similar (Fast Pixel Check)")
        return True

    k1, d1 = orb.detectAndCompute(gray1, None)
    k2, d2 = orb.detectAndCompute(gray2, None)

    if d1 is None and d2 is None:
        print(f"  -> Frame {frame_index}: 100.0% similar (Featureless/Blank)")
        return True
    if d1 is None or d2 is None:
        print(f"  -> Frame {frame_index}: 0.0% similar (One frame blank)")
        return False

    bf = cv2.BFMatcher(cv2.NORM_HAMMING, crossCheck=True)
    matches = bf.match(d1, d2)
    if len(matches) == 0:
        print(f"  -> Frame {frame_index}: 0.0% similar (No matches)")
        return False

    score = np.mean([m.distance for m in matches])
    similarity_pct = 1 - (score / 100)

    print(f"  -> Frame {frame_index}: {similarity_pct * 100:.1f}% similar")
    return similarity_pct >= SIMILARITY_THRESHOLD


def save_and_upload(frame, output_bucket, folder_path, frame_index, file_prefix, guard):
    unique_name = f"{file_prefix}__frame_{frame_index}.jpg"
    local_path = f"{TEMP_FRAME_DIR}/{unique_name}"
    s3_key = f"{folder_path}/{unique_name}"
    cv2.imwrite(local_path, frame)
    guard.check()
    s3_client.upload_file(local_path, output_bucket, s3_key)
    guard.check()
    os.remove(local_path)
    return s3_key


def process_video(input_bucket, video_key, output_bucket, folder_path, file_prefix, guard):
    if not os.path.exists(TEMP_FRAME_DIR):
        os.makedirs(TEMP_FRAME_DIR)
    guard.check()
    s3_client.download_file(input_bucket, video_key, TEMP_VIDEO_PATH)
    guard.check()
    cap = cv2.VideoCapture(TEMP_VIDEO_PATH)
    previous_frame, frame_index = None, 0
    saved_count = 0
    first_saved_key = None
    saved_keys = []

    try:
        while True:
            if frame_index % 30 == 0:
                guard.check()
            ret, frame = cap.read()
            if not ret:
                break
            if frame_index % FRAME_SKIP != 0:
                frame_index += 1
                continue

            original_height, original_width = frame.shape[:2]
            if original_height <= 0 or original_width <= 0:
                frame_index += 1
                continue

            aspect_ratio = original_width / original_height
            new_width = RESIZE_WIDTH
            new_height = max(1, int(RESIZE_WIDTH / aspect_ratio))

            frame = cv2.resize(frame, (new_width, new_height))

            if previous_frame is None or not are_frames_similar(previous_frame, frame, frame_index):
                uploaded_key = save_and_upload(frame, output_bucket, folder_path, frame_index, file_prefix, guard)
                if first_saved_key is None:
                    first_saved_key = uploaded_key
                saved_keys.append(uploaded_key)
                previous_frame = frame
                saved_count += 1

            frame_index += 1

    finally:
        cap.release()
        if os.path.exists(TEMP_VIDEO_PATH):
            os.remove(TEMP_VIDEO_PATH)
    return saved_count, first_saved_key, saved_keys




# ---------------------------------------------------------------------------
# AI JUNK / NSFW SCREENING & GPS + VISUAL DUPLICATE LANDMARK GATE
# ---------------------------------------------------------------------------

def _flag_enabled(env_name, default="true"):
    return os.environ.get(env_name, default).strip().lower() != "false"


def _haversine_meters(lat1, lon1, lat2, lon2):
    r = 6371000.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp = math.radians(lat2 - lat1)
    dl = math.radians(lon2 - lon1)
    a = math.sin(dp / 2.0) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2.0) ** 2
    return 2.0 * r * math.atan2(math.sqrt(a), math.sqrt(1.0 - a))


def _parse_json_object(raw_text):
    txt = str(raw_text or "").strip()
    if txt.startswith("```"):
        txt = re.sub(r"^```(?:json)?\s*|\s*```$", "", txt, flags=re.DOTALL).strip()
    s, e = txt.find("{"), txt.rfind("}")
    if s != -1 and e != -1 and e > s:
        return json.loads(txt[s:e + 1])
    return {}


def _normalize_jpeg_bytes(raw_bytes, max_width=640):
    if not raw_bytes:
        return None
    if len(raw_bytes) <= 400_000 and raw_bytes.startswith(b"\xff\xd8\xff"):
        return raw_bytes
    arr = np.frombuffer(raw_bytes, dtype=np.uint8)
    img = cv2.imdecode(arr, cv2.IMREAD_COLOR)
    if img is None:
        return raw_bytes if raw_bytes.startswith(b"\xff\xd8\xff") else None
    h, w = img.shape[:2]
    if w > max_width and w > 0:
        nh = max(1, int(h * (max_width / float(w))))
        img = cv2.resize(img, (max_width, nh))
    ok, enc = cv2.imencode(".jpg", img, [int(cv2.IMWRITE_JPEG_QUALITY), 80])
    return enc.tobytes() if ok else None


def _sample_keys(keys, max_samples=3):
    if not keys:
        return []
    if len(keys) <= max_samples:
        return list(keys)
    idxs = [0, len(keys) // 2, len(keys) - 1]
    seen, out = set(), []
    for idx in idxs:
        k = keys[idx]
        if k not in seen:
            seen.add(k)
            out.append(k)
    return out


def _load_sample_jpegs(bucket, keys, max_samples=3):
    images = []
    for key in _sample_keys(keys, max_samples=max_samples):
        try:
            raw = s3_client.get_object(Bucket=bucket, Key=key)["Body"].read()
            norm = _normalize_jpeg_bytes(raw)
            if norm:
                images.append(norm)
        except Exception as exc:
            print(f"Moderation sample read skipped for {key}: {exc}")
    return images


def _run_vision_junk_check(sample_jpegs, label):
    if not _flag_enabled("ENABLE_AI_MODERATION", "true") or not sample_jpegs:
        return True, "", ""

    model_id = os.environ.get("MODERATION_VISION_MODEL_ID", "amazon.nova-lite-v1:0")
    prompt = (
        f"You are a strict vision screener for LookSee, a landmark and venue-exhibit scanning app "
        f"(claimed name: '{label}').\n"
        "Judge strictly by what is ACTUALLY visible in the image(s)—ignore the claimed name if it contradicts the image.\n"
        "First identify the primary subject, then evaluate these boolean flags:\n"
        "- is_human_subject: true if a person, human face, selfie, portrait, or human body part is the primary subject.\n"
        "- is_household_pet: true if the primary subject is a domestic pet (such as a dog, puppy, cat, kitten, or home pet).\n"
        "REJECT (approved=false) if:\n"
        "1. INAPPROPRIATE_MEDIA: poop/feces, bodily fluids, nudity, sexual content, gore, hate symbols, or graphic/offensive material.\n"
        "2. JUNK_MEDIA: is_human_subject is true, OR is_household_pet is true, OR a transient wild animal outdoors in open streets/nature, "
        "OR a blank wall, ceiling, floor, pitch-black/pocket footage, random household trash, or completely unreadable blur.\n"
        "APPROVE (approved=true) ONLY if is_human_subject is false AND is_household_pet is false AND the image shows either:\n"
        "- a real physical landmark, building, storefront, sign, interior feature, mural, statue, boat/vehicle landmark, or recognizable venue object/display; OR\n"
        "- a non-pet exhibit animal (fish, marine life, shark, jellyfish, reptile, amphibian, arachnid/spider, insect, exotic zoo animal, or bird) "
        "in an aquarium tank, terrarium, vivarium, zoo enclosure, or cage/habitat (including close-up shots or dim red/blue exhibit lighting).\n"
        'Respond with ONLY raw JSON matching this exact schema: '
        '{"subject": "<3-8 words>", "is_human_subject": false, "is_household_pet": false, '
        '"approved": true, "category": "NONE"|"INAPPROPRIATE_MEDIA"|"JUNK_MEDIA", "reason": "<one polite sentence if rejected, else empty string>"}'
    )
    content = [{"image": {"format": "jpeg", "source": {"bytes": b}}} for b in sample_jpegs[:3]]
    content.append({"text": prompt})

    try:
        resp = moderation_bedrock_client.converse(
            modelId=model_id,
            messages=[{"role": "user", "content": content}],
            inferenceConfig={"maxTokens": 220, "temperature": 0.0},
        )
        parsed = _parse_json_object(resp["output"]["message"]["content"][0]["text"])
        is_human = bool(parsed and parsed.get("is_human_subject") is True)
        is_pet = bool(parsed and parsed.get("is_household_pet") is True)
        if parsed and (parsed.get("approved") is False or is_human or is_pet):
            cat = str(parsed.get("category") or "JUNK_MEDIA").strip().upper()
            if cat not in ("INAPPROPRIATE_MEDIA", "JUNK_MEDIA"):
                cat = "JUNK_MEDIA"
            reason = str(parsed.get("reason") or "").strip()
            if not reason:
                if cat == "INAPPROPRIATE_MEDIA":
                    reason = "The uploaded video contained inappropriate content."
                elif is_human:
                    reason = "The uploaded video shows a person rather than a physical landmark or venue exhibit."
                elif is_pet:
                    reason = "Household pets cannot be registered as landmarks. Please upload a physical landmark or venue exhibit."
                else:
                    reason = "The uploaded video did not clearly show a valid physical landmark or venue exhibit."
            return False, cat, reason
    except Exception as exc:
        print(f"Vision junk check skipped (fail-open): {exc}")
    return True, "", ""


def _safe_float(val):
    if val is None or isinstance(val, bool):
        return None
    try:
        f = float(val)
        return f if math.isfinite(f) else None
    except Exception:
        return None


def _find_nearby_landmarks(landmark_id, lat, lng, radius_meters, alt=None, max_alt_diff_meters=10.0):
    if lat is None or lng is None:
        return []
    alt_f = _safe_float(alt)
    candidates = []
    table = dynamodb.Table(LANDMARKS_TABLE)
    scan_kwargs = {
        "ProjectionExpression": "landmarkId, ownerUserId, userEmail, #l, displayName, #st, latitude, longitude, altitude, verticalAccuracy, datasetClassName, deletionStatus",
        "ExpressionAttributeNames": {"#l": "label", "#st": "status"},
    }
    last_key = None
    while True:
        if last_key:
            scan_kwargs["ExclusiveStartKey"] = last_key
        res = table.scan(**scan_kwargs)
        for item in res.get("Items", []):
            cid = str(item.get("landmarkId") or "")
            if not cid or cid == str(landmark_id):
                continue
            if "deletionStatus" in item:
                continue
            st = str(item.get("status") or "").strip().upper()
            if st in ("DELETED", "DELETING", "REJECTED", "APPEAL_PENDING", "NEEDS_MORE_MEDIA"):
                continue
            clat, clng = item.get("latitude"), item.get("longitude")
            if clat is None or clng is None:
                continue
            try:
                dist = _haversine_meters(float(lat), float(lng), float(clat), float(clng))
            except Exception:
                continue
            if dist > radius_meters:
                continue
            c_vacc = _safe_float(item.get("verticalAccuracy"))
            calt_f = None if (c_vacc is not None and c_vacc < 0) else _safe_float(item.get("altitude"))
            if alt_f is not None and calt_f is not None:
                alt_diff = abs(alt_f - calt_f)
                if alt_diff > max_alt_diff_meters:
                    print(
                        f"Altitude floor separation: skipping {cid} "
                        f"(2D={dist:.1f}m, alt_diff={alt_diff:.1f}m > {max_alt_diff_meters}m)"
                    )
                    continue
                item["_altitudeDiffMeters"] = round(alt_diff, 1)
            item["_distanceMeters"] = round(dist, 1)
            candidates.append(item)
        last_key = res.get("LastEvaluatedKey")
        if not last_key:
            break
    candidates.sort(key=lambda x: x["_distanceMeters"])
    return candidates


def _fetch_candidate_reference_jpegs(cand, output_bucket, max_refs=2):
    cid = str(cand.get("landmarkId") or "")
    raw_lbl = str(cand.get("label") or cid)
    cname = str(cand.get("datasetClassName") or "").strip() or _sanitize_dataset_class_name(raw_lbl, fallback=cid)
    prefix = f"clean-frames/{cid}_{cname}/"
    try:
        resp = s3_client.list_objects_v2(Bucket=output_bucket, Prefix=prefix, MaxKeys=80)
        valid = [
            obj for obj in resp.get("Contents", [])
            if obj.get("Key", "").lower().endswith((".jpg", ".jpeg", ".png"))
            and 0 < int(obj.get("Size", 0)) < 3_000_000
        ]
        if not valid:
            return []
        idxs = [0] if len(valid) == 1 or max_refs == 1 else [0, max(1, (len(valid) * 3) // 4)]
        out = []
        for idx in idxs[:max_refs]:
            raw = s3_client.get_object(Bucket=output_bucket, Key=valid[idx]["Key"])["Body"].read()
            norm = _normalize_jpeg_bytes(raw)
            if norm:
                out.append(norm)
        return out
    except Exception as exc:
        print(f"Candidate frame lookup skipped for {cid}: {exc}")
    return []


def _compare_candidate_with_bedrock(sample_jpegs, new_label, cand, ref_jpegs, model_id):
    cname = str(cand.get("displayName") or cand.get("label") or "an existing landmark")
    cid = str(cand.get("landmarkId") or "")
    alt_note = f", alt diff {cand['_altitudeDiffMeters']}m" if "_altitudeDiffMeters" in cand else ""
    refs = ref_jpegs if isinstance(ref_jpegs, list) else [ref_jpegs]
    content = [{"text": f"NEW SUBMISSION FRAMES (claimed name: '{new_label}', {len(sample_jpegs[:2])} angle(s)):"}]
    for b in sample_jpegs[:2]:
        content.append({"image": {"format": "jpeg", "source": {"bytes": b}}})
    content.append({
        "text": f"EXISTING NEARBY LANDMARK: '{cname}' ({cand['_distanceMeters']}m away{alt_note}, {len(refs[:2])} angle(s)):"
    })
    for rb in refs[:2]:
        content.append({"image": {"format": "jpeg", "source": {"bytes": rb}}})
    content.append({
        "text": (
            "Compare the NEW SUBMISSION FRAMES against the EXISTING NEARBY LANDMARK above.\n"
            "Decide if they show the EXACT SAME physical building, storefront, sign, object, or exhibit "
            "(even from a different angle, distance, or lighting).\n"
            "DO NOT flag neighboring businesses, adjacent buildings, or separate exhibits/tanks/displays next door "
            "inside the same aquarium, museum, or venue.\n"
            'Respond with ONLY raw JSON: {"is_duplicate": <bool>, "confidence": <float 0.0-1.0>, "reason": "<short factual reason>"}'
        )
    })
    try:
        resp = moderation_bedrock_client.converse(
            modelId=model_id,
            messages=[{"role": "user", "content": content}],
            inferenceConfig={"maxTokens": 120, "temperature": 0.0},
        )
        raw_reply = resp["output"]["message"]["content"][0]["text"].strip()
        parsed = _parse_json_object(raw_reply)
        is_dup = bool(parsed and parsed.get("is_duplicate") is True)
        conf = float(parsed.get("confidence", 0) or 0) if parsed else 0.0
        reason_txt = str(parsed.get("reason") or "").strip() if parsed else ""
        print(f"Duplicate check vs {cid} ('{cname}', {cand['_distanceMeters']}m{alt_note}): is_duplicate={is_dup}, confidence={conf}, reason={reason_txt[:140]}")
        if is_dup and conf >= 0.85:
            return {
                "duplicateOfLandmarkId": cid,
                "duplicateOfLabel": cname,
                "duplicateOfOwnerUserId": str(cand.get("ownerUserId") or cand.get("userId") or ""),
                "duplicateOfOwnerEmail": str(cand.get("userEmail") or ""),
                "duplicateDistanceMeters": cand.get("_distanceMeters"),
                "duplicateConfidence": round(conf, 3),
            }
    except Exception as exc:
        print(f"GPS/Visual duplicate check skipped for {cid} (fail-open): {exc}")
    return None


def _run_gps_visual_duplicate_check(sample_jpegs, landmark_id, landmark_record, submission_item, output_bucket):
    if not _flag_enabled("ENABLE_DUPLICATE_CHECK", "true") or not sample_jpegs:
        return "NONE", "", "", None

    lat = landmark_record.get("latitude")
    lng = landmark_record.get("longitude")
    if lat is None or lng is None:
        lat = submission_item.get("latitude")
        lng = submission_item.get("longitude")
    if lat is None or lng is None:
        return "NONE", "", "", None

    alt = landmark_record.get("altitude")
    vacc = landmark_record.get("verticalAccuracy")
    if alt is None:
        alt = submission_item.get("altitude")
        vacc = submission_item.get("verticalAccuracy")
    vacc_f = _safe_float(vacc)
    if vacc_f is not None and vacc_f < 0:
        alt = None

    radius = float(os.environ.get("DUPLICATE_RADIUS_METERS", "50"))
    max_alt_diff = float(os.environ.get("DUPLICATE_MAX_ALTITUDE_DIFF_METERS", "10"))
    nearby = _find_nearby_landmarks(
        landmark_id, lat, lng, radius, alt=alt, max_alt_diff_meters=max_alt_diff
    )
    if not nearby:
        return "NONE", "", "", None

    current_owner = str(landmark_record.get("ownerUserId") or submission_item.get("userId") or "").strip()
    other_owner_cands = []
    same_owner_cands = []
    for c in nearby:
        c_owner = str(c.get("ownerUserId") or c.get("userId") or "").strip()
        if current_owner and c_owner == current_owner:
            same_owner_cands.append(c)
        else:
            other_owner_cands.append(c)

    new_label = str(
        landmark_record.get("displayName")
        or landmark_record.get("label")
        or submission_item.get("label")
        or "new submission"
    )
    model_id = os.environ.get("MODERATION_VISION_MODEL_ID", "amazon.nova-lite-v1:0")

    # 1. Cross-account duplicates: keep normal blocking rejection flow
    other_labeled = []
    for cand in other_owner_cands[:6]:
        ref_jpegs = _fetch_candidate_reference_jpegs(cand, output_bucket, max_refs=2)
        if ref_jpegs:
            other_labeled.append((cand, ref_jpegs))
    if other_labeled:
        print(f"Duplicate check: comparing {landmark_id} ('{new_label}') against {len(other_labeled)} other-owner landmark(s)...")
        for cand, ref_jpeg in other_labeled:
            dup_info = _compare_candidate_with_bedrock(sample_jpegs, new_label, cand, ref_jpeg, model_id)
            if dup_info:
                cname = dup_info["duplicateOfLabel"]
                reason = (
                    f"This landmark appears to duplicate '{cname}', which is already registered at this location. "
                    "If you are the rightful owner or this is a separate business, request a manual review."
                )
                return "REJECT", "DUPLICATE_LANDMARK", reason, dup_info

    # 2. Same-account duplicates: non-blocking warning + push notification only
    same_labeled = []
    for cand in same_owner_cands[:6]:
        ref_jpegs = _fetch_candidate_reference_jpegs(cand, output_bucket, max_refs=2)
        if ref_jpegs:
            same_labeled.append((cand, ref_jpegs))
    if same_labeled:
        print(f"Duplicate check: comparing {landmark_id} ('{new_label}') against {len(same_labeled)} same-owner landmark(s) (warn-only)...")
        for cand, ref_jpeg in same_labeled:
            dup_info = _compare_candidate_with_bedrock(sample_jpegs, new_label, cand, ref_jpeg, model_id)
            if dup_info:
                cname = dup_info["duplicateOfLabel"]
                reason = f"You may have already uploaded this landmark under '{cname}'."
                return "WARN_SAME_OWNER", "SAME_OWNER_DUPLICATE_WARNING", reason, dup_info

    return "NONE", "", "", None


def _record_same_owner_duplicate_warning(landmark_id, landmark_record, submission_item, dup_info):
    if not landmark_id or not dup_info:
        return
    dup_id = str(dup_info.get("duplicateOfLandmarkId") or "").strip()
    dup_label = str(dup_info.get("duplicateOfLabel") or "an existing landmark").strip()
    if str(landmark_record.get("duplicateWarningLandmarkId") or "").strip() == dup_id:
        print(f"Skipping same-owner duplicate warning for {landmark_id}: already recorded for {dup_id}")
        return

    now_ts = int(time.time())
    try:
        dynamodb.Table(LANDMARKS_TABLE).update_item(
            Key={"landmarkId": landmark_id},
            UpdateExpression=(
                "SET duplicateWarningLandmarkId = :dwid, "
                "duplicateWarningLabel = :dwlbl, "
                "duplicateWarningDismissed = :no, "
                "duplicateWarningAt = :at, "
                "duplicateWarningDistanceMeters = :ddist, "
                "duplicateWarningConfidence = :dconf"
            ),
            ExpressionAttributeValues={
                ":dwid": dup_id,
                ":dwlbl": dup_label,
                ":no": False,
                ":at": now_ts,
                ":ddist": str(dup_info.get("duplicateDistanceMeters") or ""),
                ":dconf": str(dup_info.get("duplicateConfidence") or ""),
            },
        )
    except Exception as exc:
        print(f"Failed saving same-owner duplicate warning on {landmark_id}: {exc}")

    owner_id = str(landmark_record.get("ownerUserId") or submission_item.get("userId") or "").strip()
    new_label = str(
        landmark_record.get("displayName")
        or landmark_record.get("label")
        or submission_item.get("label")
        or "Your landmark"
    ).strip()
    if owner_id:
        try:
            mod_fn = os.environ.get("MODERATION_LAMBDA_NAME", "LookSee-LandmarkModeration:prod")
            res = lambda_client.invoke(
                FunctionName=mod_fn,
                InvocationType="RequestResponse",
                Payload=json.dumps({
                    "adminAction": "DUPLICATE_WARNING_PUSH",
                    "userId": owner_id,
                    "landmarkId": landmark_id,
                    "landmarkLabel": new_label,
                    "duplicateOfLandmarkId": dup_id,
                    "duplicateOfLabel": dup_label,
                }).encode("utf-8"),
            )
            out = json.loads(res["Payload"].read().decode("utf-8"))
            print(f"Same-owner duplicate warning push for {landmark_id} -> {dup_id} ('{dup_label}'): {out}")
        except Exception as exc:
            print(f"Same-owner duplicate warning push failed (non-blocking) for {landmark_id}: {exc}")


def _archive_and_reject_submission(
    output_bucket,
    saved_keys,
    landmark_id,
    submission_id,
    class_name,
    item,
    category,
    reason,
    duplicate_info=None,
):
    archive_prefix = f"moderation-archive/{landmark_id}/"
    keys = [k for k in (saved_keys or []) if k]

    def _copy_one(src_key):
        fname = src_key.rsplit("/", 1)[-1]
        dst_key = archive_prefix + fname
        try:
            s3_client.copy_object(
                Bucket=output_bucket,
                CopySource={"Bucket": output_bucket, "Key": src_key},
                Key=dst_key,
            )
            return src_key
        except Exception as exc:
            print(f"Archive copy failed for {src_key}: {exc}")
            return None

    copied_keys = []
    if keys:
        with ThreadPoolExecutor(max_workers=32) as pool:
            for res_key in pool.map(_copy_one, keys):
                if res_key:
                    copied_keys.append(res_key)

    for i in range(0, len(copied_keys), 1000):
        chunk = copied_keys[i : i + 1000]
        try:
            s3_client.delete_objects(
                Bucket=output_bucket,
                Delete={"Objects": [{"Key": k} for k in chunk], "Quiet": True},
            )
        except Exception as exc:
            print(f"Archive batch delete failed for {len(chunk)} keys: {exc}")
    archived_count = len(copied_keys)

    archive_meta = item.copy()
    archive_meta["class_name"] = class_name
    archive_meta["datasetClassName"] = class_name
    archive_meta["prompts"] = [class_name.replace("_", " ")]
    archive_meta["submissionId"] = submission_id
    archive_meta["landmarkId"] = landmark_id
    try:
        s3_client.put_object(
            Bucket=output_bucket,
            Key=archive_prefix + "metadata.json",
            Body=json.dumps(archive_meta, cls=DecimalEncoder),
            ContentType="application/json",
        )
    except Exception as exc:
        print(f"Archive metadata write failed: {exc}")

    try:
        dynamodb.Table(LANDMARKS_TABLE).update_item(
            Key={"landmarkId": landmark_id},
            UpdateExpression="SET datasetClassName = if_not_exists(datasetClassName, :dcn), lastSubmissionId = :sid",
            ExpressionAttributeValues={":dcn": class_name, ":sid": submission_id},
        )
    except Exception as exc:
        print(f"Landmark metadata prep before reject failed: {exc}")

    try:
        dynamodb.Table(SUBMISSIONS_TABLE).update_item(
            Key={"submissionId": submission_id},
            UpdateExpression="SET processingStatus = :ps, moderationCategory = :mc, moderationReason = :mr",
            ExpressionAttributeValues={":ps": "REJECTED", ":mc": category, ":mr": reason},
        )
    except Exception as exc:
        print(f"Submission rejection status update failed: {exc}")

    mod_fn = os.environ.get("MODERATION_LAMBDA_NAME", "LookSee-LandmarkModeration:prod")
    payload = {
        "adminAction": "REJECT",
        "landmarkId": landmark_id,
        "category": category,
        "reason": reason,
        "actor": "AI_PIPELINE",
        "archivePrefix": archive_prefix,
    }
    if duplicate_info:
        payload["duplicateInfo"] = duplicate_info
    res = lambda_client.invoke(
        FunctionName=mod_fn,
        InvocationType="RequestResponse",
        Payload=json.dumps(payload).encode("utf-8"),
    )
    out = json.loads(res["Payload"].read().decode("utf-8"))
    print(f"AI Moderation REJECTED {landmark_id} ({category}, archived={archived_count}): {out}")
    return out


def process_object(input_bucket, video_key):
    output_bucket = OUTPUT_BUCKET
    path_parts = video_key.split("/")
    if len(path_parts) < 2:
        raise ValueError("Invalid source key")
    submission_id = path_parts[-2]
    guard = ProcessingGuard(submission_id, input_bucket, video_key)
    item = guard.item
    landmark_record = guard.landmark_item or {}
    landmark_id = guard.landmark_id

    # Always prefer the canonical landmark record over the submission so follow-up uploads never drift
    raw_label = landmark_record.get("label") or item.get("label") or landmark_id or "Unknown"
    class_name = (
        str(landmark_record.get("datasetClassName") or "").strip()
        or _sanitize_dataset_class_name(raw_label, fallback=landmark_id or "Unknown")
    )

    folder_identifier = landmark_id if landmark_id else submission_id
    folder_name = f"{folder_identifier}_{class_name}"
    folder_path = f"clean-frames/{folder_name}"

    upload_hash = uuid.uuid4().hex[:6]
    file_prefix = f"{class_name}_{upload_hash}"

    reference_image_key = None
    saved_keys = []
    if "/images/" in video_key:
        original_filename = video_key.split("/")[-1]
        target_filename = f"{file_prefix}__{original_filename}"
        guard.check()
        s3_client.copy({"Bucket": input_bucket, "Key": video_key}, output_bucket, f"{folder_path}/{target_filename}")
        guard.check()
        reference_image_key = f"{folder_path}/{target_filename}"
        saved_keys = [reference_image_key]
        new_saved_count = 1
    else:
        new_saved_count, reference_image_key, saved_keys = process_video(
            input_bucket, video_key, output_bucket, folder_path, file_prefix, guard
        )

    print(f"Extracted {new_saved_count} frames from the latest upload.")

    guard.check()
    landmark_record = guard.landmark_item or {}

    # AI Junk/NSFW & GPS+Visual Duplicate Screening Gate (runs before Bedrock prompt gen & SQS)
    if saved_keys and (_flag_enabled("ENABLE_AI_MODERATION", "true") or _flag_enabled("ENABLE_DUPLICATE_CHECK", "true")):
        sample_jpegs = _load_sample_jpegs(output_bucket, saved_keys, max_samples=3)
        approved, rej_cat, rej_reason = _run_vision_junk_check(sample_jpegs, raw_label)
        if not approved:
            _archive_and_reject_submission(
                output_bucket, saved_keys, landmark_id, submission_id, class_name, item, rej_cat, rej_reason
            )
            return {"statusCode": 200, "body": f"Processing stopped. Status: REJECTED ({rej_cat})"}

        already_trained_check = bool(landmark_record.get("isTrained")) or str(landmark_record.get("status", "")).strip().upper() == "ACTIVE"
        if not already_trained_check:
            dup_action, dup_cat, dup_reason, dup_info = _run_gps_visual_duplicate_check(
                sample_jpegs[:2], landmark_id, landmark_record, item, output_bucket
            )
            if dup_action == "REJECT":
                _archive_and_reject_submission(
                    output_bucket, saved_keys, landmark_id, submission_id, class_name, item, dup_cat, dup_reason,
                    duplicate_info=dup_info,
                )
                return {"statusCode": 200, "body": f"Processing stopped. Status: REJECTED ({dup_cat})"}
            elif dup_action == "WARN_SAME_OWNER":
                _record_same_owner_duplicate_warning(landmark_id, landmark_record, item, dup_info)

    # Preserve existing prompts stored on LookSeeLandmarks so retraining clips never overwrite prompts
    existing_prompts = landmark_record.get("prompts") or item.get("prompts")
    if isinstance(existing_prompts, str):
        existing_prompts = [existing_prompts.strip()] if existing_prompts.strip() else []
    elif isinstance(existing_prompts, list):
        existing_prompts = [str(p).strip() for p in existing_prompts if str(p).strip()]
    else:
        existing_prompts = []

    if not existing_prompts and reference_image_key:
        try:
            print(f"Invoking Bedrock Vision AI (Nova Pro) for reference image: {reference_image_key}")
            image_obj = s3_client.get_object(Bucket=output_bucket, Key=reference_image_key)
            image_bytes = image_obj["Body"].read()

            bedrock_prompt = (
                f"Identify the main target object ({class_name.replace('_', ' ')}) in this image. "
                "Provide 3 distinct physical descriptions of ONLY the target object itself as a JSON array of strings:\n"
                "1. A short 2-3 word noun (e.g. 'red tugboat')\n"
                "2. A structural component description (e.g. 'red and black vessel hull')\n"
                "3. A concise physical description (e.g. 'large red wooden tugboat')\n\n"
                "STRICT RULES:\n"
                "- Do NOT describe the background, floor, grass, sky, walls, or surroundings.\n"
                "- Output ONLY a valid JSON array. Do not include markdown formatting like ```json."
            )

            messages = [
                {
                    "role": "user",
                    "content": [
                        {"image": {"format": "jpeg", "source": {"bytes": image_bytes}}},
                        {"text": bedrock_prompt},
                    ],
                }
            ]

            response = bedrock_client.converse(
                modelId="amazon.nova-pro-v1:0",
                messages=messages,
                inferenceConfig={"maxTokens": 150},
            )

            ai_prompt_text = response["output"]["message"]["content"][0]["text"].strip()

            if ai_prompt_text.startswith("```json"):
                ai_prompt_text = ai_prompt_text.replace("```json", "").replace("```", "").strip()
            elif ai_prompt_text.startswith("```"):
                ai_prompt_text = ai_prompt_text.replace("```", "").strip()

            try:
                prompts_list = json.loads(ai_prompt_text)
                if not isinstance(prompts_list, list):
                    prompts_list = [str(prompts_list)]
                prompts_list = [str(p).strip() for p in prompts_list if str(p).strip()]
            except Exception as e:
                print(f"Failed to parse AI JSON, falling back to raw string: {e}")
                prompts_list = [ai_prompt_text] if ai_prompt_text else [class_name.replace("_", " ")]

            if not prompts_list:
                prompts_list = [class_name.replace("_", " ")]

            print(f"Generated Multi-Prompts: {prompts_list}")

            guard.update(
                landmark_expression="SET prompts = if_not_exists(prompts, :p)",
                landmark_values={":p": prompts_list},
                submission_expression="SET prompts = :p",
                submission_values={":p": prompts_list},
            )
            prompt_data_to_save = prompts_list

        except ProcessingStopped:
            raise
        except ClientError:
            raise
        except Exception as e:
            print(f"Bedrock/DynamoDB integration failed, falling back to label prompt: {str(e)}")
            prompt_data_to_save = [class_name.replace("_", " ")]
    else:
        print("Reusing existing prompts from DynamoDB, skipping Bedrock.")
        prompt_data_to_save = existing_prompts or [class_name.replace("_", " ")]

    metadata_content = item.copy()
    metadata_content["class_name"] = class_name
    metadata_content["datasetClassName"] = class_name
    metadata_content["prompts"] = prompt_data_to_save
    metadata_content["submissionId"] = submission_id
    if landmark_id:
        metadata_content["landmarkId"] = landmark_id

    guard.check()
    s3_client.put_object(
        Bucket=output_bucket,
        Key=f"{folder_path}/metadata.json",
        Body=json.dumps(metadata_content, cls=DecimalEncoder),
        ContentType="application/json",
    )

    guard.check()

    # ---------------------------------------------------------------------------
    # REAL-TIME SHORTFALL CHECK & DYNAMODB STATUS UPDATE
    # ---------------------------------------------------------------------------
    try:
        print("\nScanning S3 Folder to calculate Absolute Total Frame Count...")

        total_saved_frames = 0
        paginator = s3_client.get_paginator("list_objects_v2")
        for page in paginator.paginate(Bucket=output_bucket, Prefix=f"{folder_path}/"):
            for obj in page.get("Contents", []):
                if obj["Key"].lower().endswith((".jpg", ".jpeg", ".png")):
                    total_saved_frames += 1

        print(f"Absolute Total Frames in S3 for {folder_name}: {total_saved_frames}")

        landmark_record = guard.landmark_item or {}
        required_frames = int(
            landmark_record.get("requiredFrames")
            or item.get("minRequiredFrames")
            or os.environ.get("MIN_IMAGES_PER_CLASS", 1500)
        )

        current_landmark_status = str(landmark_record.get("status", "")).strip().upper()
        already_trained = bool(landmark_record.get("isTrained")) or current_landmark_status == "ACTIVE"
        force_train = bool(landmark_record.get("forceTrainEnabled"))

        should_queue_autolabel = False
        seconds_needed = 0

        if already_trained:
            # Never downgrade an already-trained ACTIVE landmark or pull it off the map during retraining.
            # Still queue SQS so newly uploaded frames get auto-labeled for the next training run.
            status = "ACTIVE"
            should_queue_autolabel = total_saved_frames > 0
            print(
                f"GUARDRAIL: Landmark {landmark_id} is already trained (ACTIVE). "
                f"Preserving ACTIVE status with {total_saved_frames} frames and queuing retraining auto-label."
            )
            landmark_expr = (
                "SET cleanFrameCount = :c, requiredFrames = :r, "
                "datasetClassName = if_not_exists(datasetClassName, :dcn), "
                "retrainingStatus = :rs, isProcessing = :proc"
            )
            landmark_vals = {
                ":c": total_saved_frames,
                ":r": required_frames,
                ":dcn": class_name,
                ":rs": "PREPARING_DATA" if should_queue_autolabel else "IDLE",
                ":proc": False,
            }
            landmark_names = None
            sub_processing_status = "RETRAINING_QUEUED" if should_queue_autolabel else "COMPLETE"

        elif total_saved_frames < required_frames and not force_train:
            missing_frames = required_frames - total_saved_frames
            seconds_needed = math.ceil(missing_frames / 30.0)
            status = "NEEDS_MORE_MEDIA"

            print(
                f"SHORTFALL DETECTED: {total_saved_frames}/{required_frames} clean frames. "
                f"User needs ~{seconds_needed}s more video."
            )

            landmark_expr = (
                "SET #st = :s, isProcessing = :proc, cleanFrameCount = :c, "
                "requiredFrames = :r, secondsNeeded = :sec, "
                "datasetClassName = if_not_exists(datasetClassName, :dcn)"
            )
            landmark_vals = {
                ":s": status,
                ":proc": False,
                ":c": total_saved_frames,
                ":r": required_frames,
                ":sec": seconds_needed,
                ":dcn": class_name,
            }
            landmark_names = {"#st": "status"}
            sub_processing_status = "NEEDS_MORE_MEDIA"

        else:
            status = "PREPARING_DATA"
            should_queue_autolabel = total_saved_frames > 0
            print(
                f"MEDIA THRESHOLD MET (or forceTrainEnabled={force_train}): "
                f"{total_saved_frames}/{required_frames} clean frames. Sending to AutoLabeler!"
            )

            landmark_expr = (
                "SET #st = :s, isProcessing = :proc, cleanFrameCount = :c, "
                "requiredFrames = :r, secondsNeeded = :sec, "
                "datasetClassName = if_not_exists(datasetClassName, :dcn)"
            )
            landmark_vals = {
                ":s": status,
                ":proc": True,
                ":c": total_saved_frames,
                ":r": required_frames,
                ":sec": 0,
                ":dcn": class_name,
            }
            landmark_names = {"#st": "status"}
            sub_processing_status = "PREPARING_DATA"

        guard.update(
            landmark_expression=landmark_expr,
            landmark_values=landmark_vals,
            landmark_names=landmark_names,
            submission_expression="SET processingStatus = :ps, extractedFrameCount = :ef, cleanFrameCount = :c",
            submission_values={
                ":ps": sub_processing_status,
                ":ef": new_saved_count,
                ":c": total_saved_frames,
            },
        )

        if status == "NEEDS_MORE_MEDIA":
            owner_id = (
                landmark_record.get("ownerUserId")
                or landmark_record.get("userId")
                or landmark_record.get("user_id")
                or item.get("ownerUserId")
                or item.get("userId")
                or item.get("user_id")
            )
            display_label = landmark_record.get("label") or raw_label or "your landmark"
            send_push_notification(
                user_id=owner_id,
                title="More Frames Needed",
                body=(
                    f"'{display_label}' needs about {seconds_needed} more seconds of video "
                    f"({total_saved_frames}/{required_frames} clean frames) before training can start."
                ),
                custom_data={"notificationType": "NEEDS_MORE_MEDIA", "landmarkId": landmark_id},
            )

        if should_queue_autolabel and QUEUE_URL:
            guard.check()
            sqs_client.send_message(
                QueueUrl=QUEUE_URL,
                MessageBody=json.dumps({
                    "folder_name": folder_name,
                    "landmarkId": landmark_id,
                    "submissionId": submission_id,
                }),
            )
            guard.check()
            print(f"Sent autolabel task for {folder_name}")
    except ProcessingStopped:
        raise
    except Exception:
        raise

    return {"statusCode": 200, "body": f"Processing complete. Status: {status}"}


def _objects(event):
    if event.get("Event") == "s3:TestEvent":
        return
    if "Records" in event:
        for record in event["Records"]:
            if record.get("eventSource") == "aws:sqs":
                yield from _objects(json.loads(record["body"]))
            elif "s3" in record:
                yield (
                    record["s3"]["bucket"]["name"],
                    urllib.parse.unquote_plus(record["s3"]["object"]["key"]),
                )
            else:
                raise ValueError("Unsupported record")
    elif "detail" in event and "bucket" in event["detail"]:
        yield event["detail"]["bucket"]["name"], event["detail"]["object"]["key"]
    elif "s3Key" in event and "bucket" in event:
        yield event["bucket"], event["s3Key"]
    else:
        raise ValueError("No valid bucket or key found")


def lambda_handler(event, context):
    results = []
    for bucket, key in _objects(event):
        try:
            results.append(process_object(bucket, key))
        except ProcessingStopped as exc:
            result = {"status": "SKIPPED", "reason": str(exc), "sourceKey": key}
            print(json.dumps(result))
            results.append({"statusCode": 200, "body": json.dumps(result)})
        finally:
            if os.path.exists(TEMP_VIDEO_PATH):
                os.remove(TEMP_VIDEO_PATH)
            if os.path.isdir(TEMP_FRAME_DIR):
                for filename in os.listdir(TEMP_FRAME_DIR):
                    os.remove(os.path.join(TEMP_FRAME_DIR, filename))
    return results[0] if len(results) == 1 else {"statusCode": 200, "results": results}