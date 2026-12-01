import os
import json
import hashlib
import math
from datetime import datetime, timezone
from decimal import Decimal
from typing import Dict, List, Optional, Set, Tuple
from collections import defaultdict
from urllib.parse import urlparse

from deletion_guard import DeletionGuard, DeletionBlocked
from training_progress import packaging_progress, validate_run
import boto3
from boto3.dynamodb.conditions import Key
from botocore.exceptions import ClientError

guard = DeletionGuard()
s3 = boto3.client("s3")
dynamodb = boto3.resource("dynamodb")

# ---------------------------------------------------------------------------
# Environment config
# ---------------------------------------------------------------------------

BUCKET = os.environ.get("BUCKET", "looksee-models")
SRC_PREFIX = os.environ.get("SRC_PREFIX", "dataset/")
DEST_PREFIX = os.environ.get("DEST_PREFIX", "dataset-yolo/")
TRAINING_RUN_ID = os.environ.get("TRAINING_RUN_ID", "")
TRAINING_RUN_STARTED_AT = os.environ.get("TRAINING_RUN_STARTED_AT", "")
TRAIN_SPLIT = float(os.environ.get("TRAIN_SPLIT", "0.8"))
CLEAR_DEST = os.environ.get("CLEAR_DEST", "true").lower() == "true"

INCLUDE_NEGATIVES = os.environ.get("INCLUDE_NEGATIVES", "true").lower() == "true"
NEG_PREFIX = os.environ.get("NEG_PREFIX", f"{SRC_PREFIX.rstrip('/')}/negatives/")
GLOBAL_NEG_PREFIX = os.environ.get("GLOBAL_NEG_PREFIX", f"{SRC_PREFIX.rstrip('/')}/negatives/global/")
NEG_RATIO = float(os.environ.get("NEG_RATIO", "1.0"))
NEG_MAX = int(os.environ.get("NEG_MAX", "500"))
ALLOW_LEGACY_NEGATIVE_FALLBACK = os.environ.get("ALLOW_LEGACY_NEGATIVE_FALLBACK", "true").lower() == "true"

INCLUDE_HARD_NEGATIVES = os.environ.get("INCLUDE_HARD_NEGATIVES", "false").lower() == "true"
HARD_NEG_ROOT = os.environ.get("HARD_NEG_ROOT", f"{SRC_PREFIX.rstrip('/')}/negatives/by-landmark/")
HARD_NEG_RATIO = float(os.environ.get("HARD_NEG_RATIO", "0.25"))
HARD_NEG_MAX_PER_LANDMARK = int(os.environ.get("HARD_NEG_MAX_PER_LANDMARK", "25"))

BALANCE_STRATEGY = os.environ.get("BALANCE_STRATEGY", "none").lower()
MAX_IMAGES_PER_CLASS = int(os.environ.get("MAX_IMAGES_PER_CLASS", "2200"))
MIN_IMAGES_PER_CLASS = int(os.environ.get("MIN_IMAGES_PER_CLASS", "1500"))

LANDMARKS_TABLE = os.environ.get("LANDMARKS_TABLE", "LookSeeLandmarks")
PUBLISHED_CLUSTER_MAPPINGS_TABLE = os.environ.get("PUBLISHED_CLUSTER_MAPPINGS_TABLE", "LookSeePublishedClusterMappings")
MODEL_VERSIONS_TABLE = os.environ.get("MODEL_VERSIONS_TABLE", "LookSeeModelVersions")
ACTIVE_DEPLOYMENT_ID = os.environ.get("ACTIVE_DEPLOYMENT_ID", "ACTIVE_DEPLOYMENT_IOS")
MAPPING_VERSION = os.environ.get("MAPPING_VERSION", "").strip()
SOURCE_MAPPING_REVISION = os.environ.get("SOURCE_MAPPING_REVISION", "").strip()
ONLY_DIRTY = os.environ.get("ONLY_DIRTY", "false").lower() == "true"

SNAPSHOT_METADATA_LANDMARK_ID = "__METADATA__"
NEGATIVE_NAMES = {"negative", "negatives"}
IMAGE_EXTS = (".jpg", ".jpeg", ".png")
LANDMARK_MANIFEST_SCHEMA_VERSION = 2

# ---------------------------------------------------------------------------
# S3 helpers
# ---------------------------------------------------------------------------

def normalize_prefix(prefix: str) -> str:
    return f"{prefix.strip('/')}/" if prefix else ""

def list_objects(bucket: str, prefix: str) -> List[str]:
    paginator = s3.get_paginator("list_objects_v2")
    keys = []
    for page in paginator.paginate(Bucket=bucket, Prefix=prefix):
        for obj in page.get("Contents", []):
            key = obj["Key"]
            if not key.endswith("/"):
                keys.append(key)
    return keys

def delete_prefix(bucket: str, prefix: str):
    keys = list_objects(bucket, prefix)
    if not keys:
        print(f"No existing objects to delete under {prefix}")
        return
    print(f"Deleting existing objects under {prefix} ({len(keys)} objects)")
    for i in range(0, len(keys), 1000):
        chunk = keys[i:i + 1000]
        s3.delete_objects(Bucket=bucket, Delete={"Objects": [{"Key": k} for k in chunk]})

def copy_object(bucket: str, src_key: str, dest_key: str, content_type: str = None):
    guard.check_all(force=False)
    extra = {}
    if content_type:
        extra["ContentType"] = content_type
        extra["MetadataDirective"] = "REPLACE"
    s3.copy_object(Bucket=bucket, Key=dest_key, CopySource={"Bucket": bucket, "Key": src_key}, **extra)

def read_text(bucket: str, key: str) -> str:
    obj = s3.get_object(Bucket=bucket, Key=key)
    return obj["Body"].read().decode("utf-8")

def write_text(bucket: str, key: str, text: str, content_type: str = "text/plain"):
    guard.check_all(force=False)
    s3.put_object(Bucket=bucket, Key=key, Body=text.encode("utf-8"), ContentType=content_type)

# ---------------------------------------------------------------------------
# DynamoDB helpers
# ---------------------------------------------------------------------------

def label_to_s3_folder(label: str) -> str:
    return str(label or "").strip().replace("/", "_").replace("\\", "_").replace(" ", "_")

def scan_all(table, scan_kwargs: dict) -> List[dict]:
    items = []
    while True:
        response = table.scan(**scan_kwargs)
        items.extend(response.get("Items", []))
        last = response.get("LastEvaluatedKey")
        if not last:
            break
        scan_kwargs["ExclusiveStartKey"] = last
    return items

def coerce_optional_float(value, field_name: str, landmark_id: str) -> Optional[float]:
    if value is None:
        return None
    if isinstance(value, bool):
        raise ValueError(f"Invalid {field_name}: {value}")
    try:
        numeric = float(value) if isinstance(value, Decimal) else float(Decimal(str(value)))
    except Exception as exc:
        raise ValueError(f"Invalid {field_name}: {value}") from exc
    if numeric != numeric or numeric in (float("inf"), float("-inf")):
        raise ValueError(f"Non-finite {field_name}: {value}")
    return numeric

def validate_required_coordinates(metadata: dict) -> Tuple[float, float]:
    landmark_id = metadata.get("landmarkId", "<unknown>")
    raw_latitude = metadata.get("latitude")
    raw_longitude = metadata.get("longitude")
    if raw_latitude is None or raw_longitude is None:
        raise ValueError(f"Missing coordinates for {landmark_id}")
    latitude = coerce_optional_float(raw_latitude, "latitude", landmark_id)
    longitude = coerce_optional_float(raw_longitude, "longitude", landmark_id)
    return latitude, longitude

def query_published_mapping_snapshot(mapping_version: str) -> Tuple[List[dict], dict]:
    table = dynamodb.Table(PUBLISHED_CLUSTER_MAPPINGS_TABLE)
    items: List[dict] = []
    query_kwargs = {"KeyConditionExpression": Key("mappingVersion").eq(mapping_version), "ConsistentRead": True}
    while True:
        response = table.query(**query_kwargs)
        items.extend(response.get("Items", []))
        last = response.get("LastEvaluatedKey")
        if not last:
            break
        query_kwargs["ExclusiveStartKey"] = last

    metadata = next((i for i in items if i.get("landmarkId") == SNAPSHOT_METADATA_LANDMARK_ID), None)
    if not metadata:
        raise ValueError("No metadata record.")

    mapping_items = [
        i for i in items
        if i.get("landmarkId") != SNAPSHOT_METADATA_LANDMARK_ID and i.get("recordType") in (None, "LANDMARK_MAPPING")
    ]
    return mapping_items, metadata

def account_for_deleted_members(mapping_items):
    """Only durable markers can resolve a fully excluded snapshot cluster."""
    members = defaultdict(set)
    excluded = defaultdict(set)
    remaining = []
    exclusions = []
    for row in mapping_items:
        cid, lid = int(row["clusterId"]), str(row["landmarkId"])
        members[cid].add(lid)
        marker = guard.db.Table(guard.marker_name).get_item(
            Key={"landmarkId": lid}, ConsistentRead=True
        ).get("Item")
        if marker:
            excluded[cid].add(lid)
            exclusions.append({"clusterId": cid, "landmarkId": lid, "reason": "deletion_requested"})
        else:
            remaining.append(row)
    skips = [
        dict(
            clusterId=cid,
            reason="all_members_deletion_requested",
            excludedLandmarkIds=sorted(ids),
            classNames=[],
            discoveredPositiveCounts={},
        )
        for cid, ids in sorted(members.items())
        if ids == excluded[cid]
    ]
    return remaining, exclusions, skips

def get_active_model_lookup() -> Dict[int, str]:
    """Read ACTIVE_DEPLOYMENT_IOS so ONLY_DIRTY can validate carried-forward models before training."""
    table = dynamodb.Table(MODEL_VERSIONS_TABLE)
    try:
        current = table.get_item(
            Key={"modelVersionId": ACTIVE_DEPLOYMENT_ID},
            ConsistentRead=True,
        ).get("Item")
    except ClientError as exc:
        if exc.response.get("Error", {}).get("Code") == "AccessDeniedException":
            raise RuntimeError(
                f"ECS task role lacks dynamodb:GetItem permission on table {MODEL_VERSIONS_TABLE}. "
                f"Grant inline dynamodb:GetItem on {MODEL_VERSIONS_TABLE} before running with ONLY_DIRTY=true."
            ) from exc
        raise

    if not current:
        print(f"[Packager] WARNING: Could not find {ACTIVE_DEPLOYMENT_ID} in {MODEL_VERSIONS_TABLE}. All clusters will be forced dirty.")
        return {}

    cluster_ids = current.get("clusterIds", [])
    model_ids = current.get("clusterModelVersionIds", [])
    return {
        int(c_id): str(m_id)
        for c_id, m_id in zip(cluster_ids, model_ids)
    }

def validate_carry_forward_cluster(
    cluster_id: int,
    active_model_lookup: Dict[int, str],
    full_snapshot_map: Dict[str, int],
    cluster_remaining_lids: Set[str],
    landmark_id_to_metadata: Dict[str, dict],
) -> Optional[str]:
    """
    Proactively mirror FinalizationGuard.validate_model for a clean cluster
    that would otherwise be carried forward from ACTIVE_DEPLOYMENT_IOS.
    Returns None if safe to carry forward, or a reason string to force dirty.
    """
    model_id = active_model_lookup.get(cluster_id)
    if not model_id:
        return f"no model in {ACTIVE_DEPLOYMENT_ID}"

    versions_table = dynamodb.Table(MODEL_VERSIONS_TABLE)
    item = versions_table.get_item(
        Key={"modelVersionId": model_id},
        ConsistentRead=True,
    ).get("Item")
    if not item or item.get("modelVersionId") != model_id:
        return f"missing model record {model_id}"

    raw_cid = item.get("clusterId")
    if item.get("recordType") != "CLUSTER_MODEL" or raw_cid is None or int(raw_cid) != cluster_id:
        return f"invalid cluster model binding on {model_id}"

    uri = urlparse(str(item.get("modelArtifactS3Uri", "")))
    if uri.scheme != "s3" or not uri.netloc or not uri.path:
        return f"missing model artifact S3 URI on {model_id}"
    if uri.netloc != BUCKET:
        return f"model bucket {uri.netloc} differs from run bucket {BUCKET}"

    key = item.get("landmarkManifestKey")
    prefix = item.get("datasetPrefix")
    if not isinstance(prefix, str) or not prefix or key != prefix.rstrip("/") + "/landmark-manifest.json":
        return f"missing or mismatched landmarkManifestKey on {model_id}"

    try:
        obj = s3.get_object(Bucket=uri.netloc, Key=key)
        body = obj["Body"]
        try:
            manifest = json.loads(body.read())
        finally:
            body.close()
    except Exception as exc:
        return f"failed to read s3://{uri.netloc}/{key}: {exc}"

    for field in ("trainingRunId", "mappingVersion", "sourceMappingRevision"):
        if not item.get(field) or manifest.get(field) != item[field]:
            return f"manifest identity mismatch ({field}) on {model_id}"

    if manifest.get("schemaVersion") != LANDMARK_MANIFEST_SCHEMA_VERSION or manifest.get("clusterId") != cluster_id:
        return f"manifest schema or cluster mismatch on {model_id}"

    names = item.get("classNames")
    entries = manifest.get("landmarks")
    if not isinstance(names, list) or not names or not isinstance(entries, dict):
        return f"missing class membership on {model_id}"
    if manifest.get("classCount") != len(names) or set(entries) != {str(i) for i in range(len(names))}:
        return f"class count/index mismatch on {model_id}"

    model_lids: Set[str] = set()
    for i, name in enumerate(names):
        row = entries[str(i)]
        if not isinstance(row, dict):
            return f"invalid landmark entry at index {i} in {model_id}"
        lid = row.get("landmarkId")
        if row.get("classIndex") != i or row.get("datasetClassName") != name:
            return f"class order/name mismatch on {model_id}"
        if not isinstance(lid, str) or not lid or lid in model_lids:
            return f"missing or duplicate landmarkId on {model_id}"
        if full_snapshot_map.get(lid) != cluster_id:
            return (
                f"stale landmark {lid} in {model_id} "
                f"(snapshot cluster={full_snapshot_map.get(lid)}, model cluster={cluster_id})"
            )
        try:
            guard.check(lid)
        except (DeletionBlocked, ValueError) as exc:
            return f"landmark {lid} in {model_id} blocked by deletion guard ({exc})"
        model_lids.add(lid)

    # Ensure no already-trained/ACTIVE or forceTrain landmark in this cluster
    # would be silently omitted by carrying forward an older deployment model.
    for lid in sorted(cluster_remaining_lids):
        meta = landmark_id_to_metadata.get(lid)
        if not meta:
            continue
        status = str(meta.get("status") or "").strip().upper()
        if status in ("DELETING", "DELETED", "FAILED"):
            continue
        should_be_in_model = (
            bool(meta.get("isTrained"))
            or status == "ACTIVE"
            or bool(meta.get("forceTrainEnabled"))
        )
        if should_be_in_model and lid not in model_lids:
            return f"active/trained landmark {lid} missing from carried-forward {model_id}"

    return None

def load_cluster_metadata() -> Tuple[Dict[str, int], Dict[str, dict], dict]:
    landmarks_table = dynamodb.Table(LANDMARKS_TABLE)
    all_mapping_items, snapshot_metadata = query_published_mapping_snapshot(MAPPING_VERSION)
    full_snapshot_map = {str(item["landmarkId"]): int(item["clusterId"]) for item in all_mapping_items}

    remaining_mapping_items, exclusions, deletion_skips = account_for_deleted_members(all_mapping_items)
    snapshot_metadata = dict(
        snapshot_metadata,
        deletionExcludedLandmarks=exclusions,
        deletionSkippedClusters=deletion_skips,
    )

    landmark_items = scan_all(landmarks_table, {
        "ProjectionExpression": (
            "landmarkId, #lbl, shortDescription, latitude, longitude, isActive, "
            "createdAt, updatedAt, #st, forceTrainEnabled, isTrained, datasetClassName, requiredFrames"
        ),
        "ExpressionAttributeNames": {"#lbl": "label", "#st": "status"},
        "ConsistentRead": True,
    })

    landmark_id_to_metadata: Dict[str, dict] = {}
    for item in landmark_items:
        landmark_id = item.get("landmarkId")
        label = str(item.get("label", "")).strip()
        if not landmark_id or not label or label.lower() in NEGATIVE_NAMES:
            continue
        folder = str(item.get("datasetClassName") or "").strip() or label_to_s3_folder(label)
        raw_status = str(item.get("status") or "").strip().upper()
        is_trained = bool(item.get("isTrained")) or raw_status == "ACTIVE"
        resolved_status = raw_status if raw_status else ("ACTIVE" if is_trained else "PREPARING_DATA")

        landmark_id_to_metadata[landmark_id] = {
            "landmarkId": landmark_id,
            "label": label,
            "shortDescription": str(item.get("shortDescription", "")).strip(),
            "latitude": item.get("latitude"),
            "longitude": item.get("longitude"),
            "folderName": folder,
            "isActive": item.get("isActive"),
            "status": resolved_status,
            "isTrained": is_trained,
            "forceTrainEnabled": bool(item.get("forceTrainEnabled", False)),
            "requiredFrames": int(item["requiredFrames"]) if item.get("requiredFrames") is not None else MIN_IMAGES_PER_CLASS,
        }

    if ONLY_DIRTY:
        dirty_cluster_ids = {
            int(item["clusterId"])
            for item in all_mapping_items
            if bool(item.get("isDirtyForTraining"))
        }

        remaining_by_cluster: Dict[int, Set[str]] = defaultdict(set)
        for item in remaining_mapping_items:
            remaining_by_cluster[int(item["clusterId"])].add(str(item["landmarkId"]))

        active_model_lookup = get_active_model_lookup()
        forced_dirty: Dict[int, str] = {}

        for cid, cluster_lids in sorted(remaining_by_cluster.items()):
            if cid in dirty_cluster_ids:
                continue
            mismatch_reason = validate_carry_forward_cluster(
                cluster_id=cid,
                active_model_lookup=active_model_lookup,
                full_snapshot_map=full_snapshot_map,
                cluster_remaining_lids=cluster_lids,
                landmark_id_to_metadata=landmark_id_to_metadata,
            )
            if mismatch_reason:
                print(f"[Packager] Forcing cluster {cid} dirty (carry-forward incompatible: {mismatch_reason})")
                dirty_cluster_ids.add(cid)
                forced_dirty[cid] = mismatch_reason

        if forced_dirty:
            print(f"[Packager] Forced {len(forced_dirty)} stale clean cluster(s) dirty: {sorted(forced_dirty.keys())}")

        mapping_items = [
            item for item in remaining_mapping_items
            if int(item["clusterId"]) in dirty_cluster_ids
        ]
    else:
        mapping_items = remaining_mapping_items

    mapped_candidates_by_folder: Dict[str, List[dict]] = defaultdict(list)
    for item in mapping_items:
        landmark_id = item.get("landmarkId")
        cluster_id = item.get("clusterId")
        metadata = landmark_id_to_metadata.get(landmark_id)
        if metadata:
            mapped_candidates_by_folder[metadata["folderName"]].append({"clusterId": int(cluster_id), "metadata": metadata})

    folder_to_cluster: Dict[str, int] = {}
    folder_to_landmark: Dict[str, dict] = {}

    for folder, raw_candidates in mapped_candidates_by_folder.items():
        candidates = list({(c["metadata"]["landmarkId"], c["clusterId"]): c for c in raw_candidates}.values())
        if len(candidates) != 1:
            print(f"[Packager] WARNING: Ambiguous dataset folder '{folder}'. Skipping mixed landmark media.")
            continue

        owners = [m for m in landmark_id_to_metadata.values() if m["folderName"] == folder]
        if len(owners) != 1:
            print(f"[Packager] WARNING: Shared dataset folder '{folder}'. Skipping to prevent unsafe attribution.")
            continue

        try:
            guard.check(candidates[0]["metadata"]["landmarkId"])
        except DeletionBlocked as exc:
            raise RuntimeError("Eligibility changed after deletion accounting; start a fresh run") from exc

        chosen = candidates[0]
        chosen_metadata = chosen["metadata"]

        try:
            latitude, longitude = validate_required_coordinates(chosen_metadata)
        except ValueError as exc:
            print(f"[Packager] WARNING: Invalid coordinates for folder '{folder}' ({exc}). Skipping.")
            continue

        chosen_metadata["latitude"] = latitude
        chosen_metadata["longitude"] = longitude
        folder_to_cluster[folder] = chosen["clusterId"]
        folder_to_landmark[folder] = chosen_metadata

    return folder_to_cluster, folder_to_landmark, snapshot_metadata

# ---------------------------------------------------------------------------
# Dataset helpers
# ---------------------------------------------------------------------------

def stable_split(name: str, train_split: float) -> str:
    digest = hashlib.md5(name.encode("utf-8")).hexdigest()
    return "train" if (int(digest[:8], 16) / 0xFFFFFFFF) < train_split else "val"

def deterministic_sample(keys: List[str], k: int, salt: str) -> List[str]:
    if k <= 0 or k >= len(keys):
        return keys
    return sorted(keys, key=lambda x: hashlib.md5((salt + "|" + x).encode("utf-8")).hexdigest())[:k]

def safe_name(prefix: str, filename: str) -> str:
    return f"{prefix}__{filename}"

def image_keys_under(bucket: str, img_prefix: str) -> List[str]:
    keys = list_objects(bucket, img_prefix)
    return sorted([k for k in keys if k.lower().endswith(IMAGE_EXTS)])

def image_keys_for_class(bucket: str, src_prefix: str, class_name: str) -> List[str]:
    return image_keys_under(bucket, f"{normalize_prefix(src_prefix)}{class_name}/images/")

def label_key_for_image(src_prefix: str, class_name: str, image_key: str) -> str:
    stem = os.path.splitext(image_key.rsplit("/", 1)[-1])[0]
    return f"{normalize_prefix(src_prefix)}{class_name}/labels/{stem}.txt"

def rewrite_label_contents(label_text: str, class_id: int) -> str:
    new_lines = []
    for line in label_text.splitlines():
        parts = line.strip().split()
        if len(parts) == 5:
            parts[0] = str(class_id)
            new_lines.append(" ".join(parts))
    return "\n".join(new_lines)

def compute_cap(class_to_keys: Dict[str, List[str]]) -> int:
    counts = [len(v) for v in class_to_keys.values() if v]
    if not counts:
        return 0
    if BALANCE_STRATEGY == "none":
        return MAX_IMAGES_PER_CLASS if MAX_IMAGES_PER_CLASS > 0 else 0
    if BALANCE_STRATEGY == "fixed":
        return MAX_IMAGES_PER_CLASS if MAX_IMAGES_PER_CLASS > 0 else min(counts)
    if BALANCE_STRATEGY == "min":
        return min(min(counts), MAX_IMAGES_PER_CLASS) if MAX_IMAGES_PER_CLASS > 0 else min(counts)
    return 0

# ---------------------------------------------------------------------------
# Copy & Format specific class
# ---------------------------------------------------------------------------

def process_class(
    bucket: str,
    src_prefix: str,
    dest_prefix: str,
    class_name: str,
    class_id: int,
    keys: List[str]
) -> Tuple[int, int]:
    count = 0
    missing_label_count = 0

    for image_key in keys:
        original_filename = image_key.rsplit("/", 1)[-1]
        split = stable_split(f"{class_name}/{original_filename}", TRAIN_SPLIT)

        out_filename = safe_name(class_name, original_filename)
        out_stem = os.path.splitext(out_filename)[0]

        dest_img_key = f"{dest_prefix}images/{split}/{out_filename}"
        dest_lbl_key = f"{dest_prefix}labels/{split}/{out_stem}.txt"

        try:
            copy_object(bucket, image_key, dest_img_key, content_type="image/jpeg")
        except DeletionBlocked:
            raise
        except Exception as exc:
            print(f"  [{class_name}] WARNING: Failed to copy image {image_key} ({exc}). Skipping frame.")
            continue

        src_lbl_key = label_key_for_image(src_prefix, class_name, image_key)

        try:
            original_label = read_text(bucket, src_lbl_key)
        except Exception:
            original_label = ""
            missing_label_count += 1

        rewritten = rewrite_label_contents(original_label, class_id)
        write_text(bucket, dest_lbl_key, rewritten, content_type="text/plain")
        count += 1

    return count, missing_label_count

# ---------------------------------------------------------------------------
# Negative helpers
# ---------------------------------------------------------------------------

def copy_negative_images(bucket: str, dest_prefix: str, keys: List[str], split_salt_prefix: str, output_name_prefix: str) -> int:
    count = 0
    for image_key in keys:
        filename = image_key.rsplit("/", 1)[-1]
        split = stable_split(f"{split_salt_prefix}/{filename}", TRAIN_SPLIT)
        out_filename = safe_name(output_name_prefix, filename)
        out_stem = os.path.splitext(out_filename)[0]
        try:
            copy_object(bucket, image_key, f"{dest_prefix}images/{split}/{out_filename}", content_type="image/jpeg")
        except DeletionBlocked:
            raise
        except Exception as exc:
            print(f"  [Negatives] WARNING: Failed to copy negative image {image_key} ({exc}). Skipping frame.")
            continue
        write_text(bucket, f"{dest_prefix}labels/{split}/{out_stem}.txt", "", content_type="text/plain")
        count += 1
    return count

def process_global_negatives(bucket: str, dest_prefix: str, total_pos: int, cluster_id: int) -> int:
    if not INCLUDE_NEGATIVES:
        return 0
    neg_keys = image_keys_under(bucket, f"{normalize_prefix(GLOBAL_NEG_PREFIX)}images/")
    if not neg_keys and ALLOW_LEGACY_NEGATIVE_FALLBACK:
        neg_keys = image_keys_under(bucket, f"{normalize_prefix(NEG_PREFIX)}images/")
    if not neg_keys:
        return 0
    desired = min(NEG_MAX, int(total_pos * NEG_RATIO))
    if desired <= 0:
        return 0
    chosen = deterministic_sample(neg_keys, desired, salt=f"global-negatives|cluster-{cluster_id}|{dest_prefix}")
    return copy_negative_images(bucket, dest_prefix, chosen, "global-negatives", "gneg")

def process_hard_negatives_for_cluster(bucket: str, dest_prefix: str, cluster_id: int, folders: List[str], per_class_positive_counts: Dict[str, int]) -> Tuple[int, Dict[str, int]]:
    if not INCLUDE_HARD_NEGATIVES:
        return 0, {}
    total = 0
    per_landmark = {}
    for folder in folders:
        keys = image_keys_under(bucket, f"{normalize_prefix(HARD_NEG_ROOT)}{folder}/images/")
        if not keys:
            per_landmark[folder] = 0
            continue
        desired = min(HARD_NEG_MAX_PER_LANDMARK, int((per_class_positive_counts.get(folder, 0) or 0) * HARD_NEG_RATIO))
        if desired <= 0:
            per_landmark[folder] = 0
            continue
        chosen = deterministic_sample(keys, desired, salt=f"hard-negatives|cluster-{cluster_id}|{folder}|{dest_prefix}")
        copied = copy_negative_images(bucket, dest_prefix, chosen, f"hard-negatives/{folder}", f"hneg_{folder}")
        per_landmark[folder] = copied
        total += copied
    return total, per_landmark

# ---------------------------------------------------------------------------
# Output helpers
# ---------------------------------------------------------------------------

def write_manifest(bucket: str, run_dest_root: str, training_run_id: str, mapping_version: str, source_mapping_revision: str, published_mapping_count: int, cluster_summaries: List[dict], skipped_clusters: List[dict], excluded_landmarks=None):
    for row in excluded_landmarks or []:
        if not guard.db.Table(guard.marker_name).get_item(
            Key={"landmarkId": row["landmarkId"]}, ConsistentRead=True
        ).get("Item"):
            raise RuntimeError("Deletion evidence changed before manifest publication")
    manifest = {
        "trainingRunId": training_run_id, "mappingVersion": mapping_version, "sourceMappingRevision": source_mapping_revision,
        "publishedMappingCount": published_mapping_count, "sourceDatasetPrefix": SRC_PREFIX, "outputDatasetPrefix": run_dest_root,
        "balanceStrategy": BALANCE_STRATEGY, "maxImagesPerClass": MAX_IMAGES_PER_CLASS, "minImagesPerClass": MIN_IMAGES_PER_CLASS,
        "includeGlobalNegatives": INCLUDE_NEGATIVES, "globalNegPrefix": GLOBAL_NEG_PREFIX, "negRatio": NEG_RATIO, "negMax": NEG_MAX,
        "includeHardNegatives": INCLUDE_HARD_NEGATIVES, "hardNegRoot": HARD_NEG_ROOT, "hardNegRatio": HARD_NEG_RATIO, "hardNegMaxPerLandmark": HARD_NEG_MAX_PER_LANDMARK,
        "includedClusters": cluster_summaries, "skippedClusters": skipped_clusters,
        "excludedLandmarks": excluded_landmarks or []
    }
    write_text(bucket, f"{run_dest_root}manifest.json", json.dumps(manifest, indent=2, ensure_ascii=False), content_type="application/json")

def write_data_yaml(bucket: str, dest_prefix: str, class_names: List[str]):
    yaml_text = "\n".join(["train: images/train", "val: images/val", "", f"nc: {len(class_names)}", f"names: {json.dumps(class_names)}"])
    write_text(bucket, f"{dest_prefix}data.yaml", yaml_text, content_type="text/yaml")

def write_landmark_manifest(bucket, dest_prefix, cluster_id, training_run_id, mapping_version, source_mapping_revision, class_names, folder_to_landmark, per_class_positive_counts) -> str:
    landmarks = {}
    for class_index, enumerate_folder in enumerate(class_names):
        metadata = folder_to_landmark.get(enumerate_folder)
        lat, lon = validate_required_coordinates(metadata)
        landmarks[str(class_index)] = {
            "classIndex": class_index, "landmarkId": metadata["landmarkId"], "datasetClassName": enumerate_folder,
            "label": metadata["label"], "shortDescription": metadata.get("shortDescription", ""),
            "latitude": lat, "longitude": lon, "positiveImageCount": int(per_class_positive_counts.get(enumerate_folder, 0) or 0)
        }
    manifest = {
        "schemaVersion": LANDMARK_MANIFEST_SCHEMA_VERSION, "coordinateSystem": "WGS84", "clusterId": cluster_id,
        "trainingRunId": training_run_id, "mappingVersion": mapping_version, "sourceMappingRevision": source_mapping_revision,
        "generatedAt": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"), "classCount": len(class_names), "landmarks": landmarks
    }
    key = f"{dest_prefix}landmark-manifest.json"
    write_text(bucket, key, json.dumps(manifest, indent=2, ensure_ascii=False), content_type="application/json")
    return key

# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------

def main():
    validate_run(TRAINING_RUN_ID, TRAINING_RUN_STARTED_AT)
    src_prefix = normalize_prefix(SRC_PREFIX)
    dest_prefix = normalize_prefix(DEST_PREFIX)
    run_dest_root = f"{dest_prefix.rstrip('/')}/{TRAINING_RUN_ID}/" if TRAINING_RUN_ID else dest_prefix
    if not TRAINING_RUN_ID or "/" in TRAINING_RUN_ID or ".." in TRAINING_RUN_ID:
        raise ValueError("A unique TRAINING_RUN_ID without path separators is required")
    guard.ids.clear()
    if list_objects(BUCKET, run_dest_root):
        raise ValueError("Run output prefix already exists. Start a fresh execution; do not reuse partial output.")

    folder_to_cluster, folder_to_landmark, snapshot_metadata = load_cluster_metadata()
    source_mapping_revision = str(snapshot_metadata["sourceRevision"])
    published_mapping_count = int(snapshot_metadata.get("mappingCount", 0) or 0)

    cluster_to_folders: Dict[int, List[str]] = defaultdict(list)
    for folder, cluster_id in folder_to_cluster.items():
        cluster_to_folders[int(cluster_id)].append(folder)

    if not cluster_to_folders:
        write_manifest(
            BUCKET, run_dest_root, TRAINING_RUN_ID, MAPPING_VERSION, source_mapping_revision,
            published_mapping_count, [], snapshot_metadata["deletionSkippedClusters"],
            snapshot_metadata["deletionExcludedLandmarks"],
        )
        return

    cluster_summaries = []
    skipped_clusters = list(snapshot_metadata["deletionSkippedClusters"])

    for cluster_id in sorted(cluster_to_folders.keys()):
        raw_folders = sorted(cluster_to_folders[cluster_id])
        cluster_dest = f"{run_dest_root}cluster-{cluster_id}/"

        valid_folders = []
        class_to_keys: Dict[str, List[str]] = {}
        discovered_positive_counts: Dict[str, int] = {}

        for folder in raw_folders:
            metadata = folder_to_landmark.get(folder, {})
            status = str(metadata.get("status") or "").strip().upper()
            already_trained = bool(metadata.get("isTrained")) or status == "ACTIVE"
            force_train = bool(metadata.get("forceTrainEnabled", False))
            required_frames = int(metadata.get("requiredFrames") or MIN_IMAGES_PER_CLASS)
            landmark_id = metadata.get("landmarkId")

            if status in ["DELETING", "DELETED", "FAILED"]:
                print(f"  [{folder}] Skipping because DB status is {status}")
                continue

            try:
                guard.check(landmark_id)
            except DeletionBlocked as exc:
                raise RuntimeError("Eligibility changed during packaging; start a fresh run") from exc

            keys = image_keys_for_class(BUCKET, src_prefix, folder)
            target_count = len(keys)
            discovered_positive_counts[folder] = target_count

            if already_trained:
                if target_count == 0:
                    print(f"  [{folder}] WARNING: Already-trained landmark has 0 labeled images in S3. Skipping without downgrading ACTIVE.")
                    continue
                print(f"  [{folder}] RETRAIN: Keeping already-trained ACTIVE landmark in cluster ({target_count} frames).")
                if landmark_id:
                    try:
                        packaging_progress(
                            guard, landmark_id, "TRAINING",
                            TRAINING_RUN_ID, TRAINING_RUN_STARTED_AT,
                            {"cleanFrameCount": target_count, "requiredFrames": required_frames},
                        )
                        guard.ids.add(landmark_id)
                    except DeletionBlocked as exc:
                        raise RuntimeError("Eligibility changed during packaging; start a fresh run") from exc
            else:
                # Do not interrupt an in-progress AutoLabeler job by downgrading PREPARING_DATA prematurely
                if status == "PREPARING_DATA" and not force_train and target_count < required_frames:
                    print(f"  [{folder}] Still PREPARING_DATA ({target_count}/{required_frames} frames). Waiting for AutoLabeler.")
                    continue

                if target_count == 0 or (target_count < required_frames and not force_train):
                    missing_frames = max(0, required_frames - target_count)
                    seconds_needed = math.ceil(missing_frames / 30.0) if missing_frames > 0 else math.ceil(required_frames / 30.0)
                    print(f"  [{folder}] SHORTFALL: {target_count}/{required_frames} labeled frames. Skipping.")

                    if landmark_id:
                        try:
                            packaging_progress(
                                guard, landmark_id, "NEEDS_MORE_MEDIA",
                                TRAINING_RUN_ID, TRAINING_RUN_STARTED_AT,
                                {
                                    "cleanFrameCount": target_count,
                                    "requiredFrames": required_frames,
                                    "secondsNeeded": seconds_needed,
                                },
                            )
                        except DeletionBlocked as exc:
                            raise RuntimeError("Eligibility changed during packaging; start a fresh run") from exc
                    continue

                if force_train:
                    print(f"  [{folder}] FORCE TRAIN ENABLED. Bypassing minimum frame requirements ({target_count} frames).")
                else:
                    print(f"  [{folder}] MEDIA MET: {target_count}/{required_frames} frames. Included in cluster.")

                if landmark_id:
                    try:
                        packaging_progress(
                            guard, landmark_id, "TRAINING",
                            TRAINING_RUN_ID, TRAINING_RUN_STARTED_AT,
                            {"cleanFrameCount": target_count, "requiredFrames": required_frames, "secondsNeeded": 0},
                        )
                        guard.ids.add(landmark_id)
                    except DeletionBlocked as exc:
                        raise RuntimeError("Eligibility changed during packaging; start a fresh run") from exc

            valid_folders.append(folder)
            class_to_keys[folder] = keys

        folders = valid_folders

        if not folders:
            skipped_clusters.append({
                "clusterId": cluster_id,
                "reason": "no_positive_images_or_failed_threshold",
                "classNames": raw_folders,
                "discoveredPositiveCounts": discovered_positive_counts,
            })
            print(f"  WARNING: Cluster {cluster_id} failed the media threshold or is empty. Skipping cluster.")
            continue

        class_id_map = {folder: idx for idx, folder in enumerate(folders)}
        cap = compute_cap(class_to_keys)

        total_pos = 0
        total_missing_labels = 0
        per_class_positive_counts: Dict[str, int] = {}
        per_class_missing_label_counts: Dict[str, int] = {}

        for folder in folders:
            class_id = class_id_map[folder]
            keys = class_to_keys[folder]

            selected_keys = keys
            if cap > 0:
                selected_keys = deterministic_sample(keys, cap, salt=f"class|{folder}|{cluster_dest}")

            processed_count, missing_label_count = process_class(
                bucket=BUCKET, src_prefix=src_prefix, dest_prefix=cluster_dest,
                class_name=folder, class_id=class_id, keys=selected_keys,
            )

            per_class_positive_counts[folder] = processed_count
            per_class_missing_label_counts[folder] = missing_label_count
            total_pos += processed_count
            total_missing_labels += missing_label_count

        guard.check_all()
        global_negative_count = process_global_negatives(BUCKET, cluster_dest, total_pos, cluster_id)
        hard_negative_count, per_landmark_hard_negative_counts = process_hard_negatives_for_cluster(
            BUCKET, cluster_dest, cluster_id, folders, per_class_positive_counts
        )
        guard.check_all()
        write_data_yaml(BUCKET, cluster_dest, folders)

        landmark_manifest_key = write_landmark_manifest(
            bucket=BUCKET, dest_prefix=cluster_dest, cluster_id=cluster_id, training_run_id=TRAINING_RUN_ID,
            mapping_version=MAPPING_VERSION, source_mapping_revision=source_mapping_revision,
            class_names=folders, folder_to_landmark=folder_to_landmark, per_class_positive_counts=per_class_positive_counts,
        )

        total_image_count = total_pos + global_negative_count + hard_negative_count
        cluster_summaries.append({
            "clusterId": cluster_id, "trainingRunId": TRAINING_RUN_ID, "mappingVersion": MAPPING_VERSION,
            "sourceMappingRevision": source_mapping_revision, "datasetPrefix": cluster_dest, "classNames": folders,
            "landmarkManifestKey": landmark_manifest_key, "landmarkManifestSchemaVersion": LANDMARK_MANIFEST_SCHEMA_VERSION,
            "imageCount": total_pos, "positiveImageCount": total_pos, "globalNegativeCount": global_negative_count,
            "hardNegativeCount": hard_negative_count, "totalImageCount": total_image_count,
            "discoveredPositiveCounts": discovered_positive_counts, "perClassPositiveCounts": per_class_positive_counts,
            "perClassMissingLabelCounts": per_class_missing_label_counts, "missingLabelCount": total_missing_labels,
            "perLandmarkHardNegativeCounts": per_landmark_hard_negative_counts, "balanceStrategy": BALANCE_STRATEGY,
            "capPerClass": cap, "globalNegPrefix": normalize_prefix(GLOBAL_NEG_PREFIX), "hardNegRoot": normalize_prefix(HARD_NEG_ROOT),
        })

    guard.check_all()
    write_manifest(
        BUCKET, run_dest_root, TRAINING_RUN_ID, MAPPING_VERSION, source_mapping_revision,
        published_mapping_count, cluster_summaries, skipped_clusters,
        snapshot_metadata["deletionExcludedLandmarks"],
    )

if __name__ == "__main__":
    main()