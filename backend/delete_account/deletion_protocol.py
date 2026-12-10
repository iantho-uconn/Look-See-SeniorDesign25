"""Permanent deletion markers and the activation fence shared by all writers.

A deletion writer MUST advance EPOCH_ID atomically with its marker/main update.
Do not reset this row or delete markers. Direct console edits bypass the fence.
"""
import os
import time
import boto3
from boto3.dynamodb.types import TypeSerializer

REGION = os.environ.get('AWS_REGION', 'us-east-1')
LANDMARKS_TABLE = os.environ.get('LANDMARKS_TABLE', 'LookSeeLandmarks')
DELETIONS_TABLE = os.environ.get('DELETIONS_TABLE', 'LookSeeLandmarkDeletions')
MODEL_VERSIONS_TABLE = os.environ.get('MODEL_VERSIONS_TABLE', 'LookSeeModelVersions')
EPOCH_ID = '__LANDMARK_DELETION_EPOCH__'
_serializer = TypeSerializer()


def av(values):
    return {k: _serializer.serialize(v) for k, v in values.items()}


class DeletionBlocked(RuntimeError):
    pass


class DeletionProtocol:
    def __init__(self):
        self.db = boto3.resource('dynamodb', region_name=REGION)
        self.client = boto3.client('dynamodb', region_name=REGION)
        self.main = self.db.Table(LANDMARKS_TABLE)
        self.markers = self.db.Table(DELETIONS_TABLE)
        self.models = self.db.Table(MODEL_VERSIONS_TABLE)

    def marker(self, landmark_id):
        return self.markers.get_item(Key={'landmarkId': landmark_id}, ConsistentRead=True).get('Item')

    def landmark(self, landmark_id):
        return self.main.get_item(Key={'landmarkId': landmark_id}, ConsistentRead=True).get('Item')

    def request(self, landmark, owner_id, email=''):
        """Ownership/label checked again in the transaction; all three writes or none.

        Retried requests keep the original snapshot and completed cleanup status.
        An extra counter increment on a duplicate request is safe (conservative).
        """
        landmark_id = landmark['landmarkId']
        label = landmark.get('label')
        if not isinstance(label, str) or not label.strip():
            raise ValueError('Landmark label is missing; deletion cannot be safely queued.')
        now = int(time.time())
        self.client.transact_write_items(TransactItems=[
            {'Update': {
                'TableName': LANDMARKS_TABLE, 'Key': av({'landmarkId': landmark_id}),
                'UpdateExpression': 'SET isActive = :false, deletionStatus = :deleting, #s = :deleting, '
                    'deletionRequestedAt = if_not_exists(deletionRequestedAt, :at), '
                    'deletionRequestedBy = :owner, updatedAt = :updated',
                'ConditionExpression': 'attribute_exists(landmarkId) AND ownerUserId = :owner AND #label = :label',
                'ExpressionAttributeNames': {'#s': 'status', '#label': 'label'},
                'ExpressionAttributeValues': av({':false': False, ':deleting': 'DELETING', ':at': now,
                    ':owner': owner_id, ':updated': str(now), ':label': label})}},
            {'Update': {
                'TableName': DELETIONS_TABLE, 'Key': av({'landmarkId': landmark_id}),
                'UpdateExpression': 'SET #s = if_not_exists(#s, :pending), '
                    'cleanupStatus = if_not_exists(cleanupStatus, :pending), '
                    'ownerUserId = if_not_exists(ownerUserId, :owner), '
                    'requestedBy = if_not_exists(requestedBy, :owner), '
                    'requestedByEmail = if_not_exists(requestedByEmail, :email), '
                    'requestedAt = if_not_exists(requestedAt, :at), '
                    'landmarkLabel = if_not_exists(landmarkLabel, :label), '
                    'updatedAt = :at, protocolVersion = :version',
                'ConditionExpression': '(attribute_not_exists(ownerUserId) OR ownerUserId = :owner) '
                    'AND (attribute_not_exists(landmarkLabel) OR landmarkLabel = :label)',
                'ExpressionAttributeNames': {'#s': 'status'},
                'ExpressionAttributeValues': av({':pending': 'PENDING', ':owner': owner_id, ':email': email,
                    ':at': now, ':label': label, ':version': 'deletion-fence-v1'})}},
            {'Update': {
                'TableName': MODEL_VERSIONS_TABLE, 'Key': av({'modelVersionId': EPOCH_ID}),
                'UpdateExpression': 'SET recordType = :type, updatedAt = :at ADD deletionEpoch :one',
                'ExpressionAttributeValues': av({':type': 'DELETION_FENCE', ':at': now, ':one': 1})}}
        ])
        return self.marker(landmark_id)

    def epoch(self):
        item = self.models.get_item(Key={'modelVersionId': EPOCH_ID}, ConsistentRead=True).get('Item')
        if item is None:
            return None
        value = item.get('deletionEpoch')
        if value is None or int(value) != value or value < 1:
            raise RuntimeError('Invalid deletion fence: refusing activation')
        return value

    def epoch_condition(self, observed):
        check = {'TableName': MODEL_VERSIONS_TABLE, 'Key': av({'modelVersionId': EPOCH_ID})}
        if observed is None:
            check['ConditionExpression'] = 'attribute_not_exists(modelVersionId)'
        else:
            check.update(ConditionExpression='deletionEpoch = :epoch',
                         ExpressionAttributeValues=av({':epoch': observed}))
        return {'ConditionCheck': check}

    def check(self, landmark_id):
        if self.marker(landmark_id) is not None:
            raise DeletionBlocked(f'deletion_requested: {landmark_id}')
        item = self.landmark(landmark_id)
        if not item:
            raise DeletionBlocked(f'landmark_missing: {landmark_id}')
        if 'deletionStatus' in item or str(item.get('status', '')).upper() in {'DELETING', 'DELETED'}:
            raise DeletionBlocked(f'deletion_requested: {landmark_id}')
        return item
