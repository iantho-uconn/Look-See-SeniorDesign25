"""Versioned token lots. Pure decisions and conditional DynamoDB actions.

Included tokens carry into a verified contiguous paid renewal, with a new allowance.
Purchased lots have no expiry. All writes compare revision AND cached balance.
"""
import copy
import hashlib
import json
from decimal import Decimal
from boto3.dynamodb.types import TypeSerializer, TypeDeserializer

VERSION = 1
SER = TypeSerializer()
DES = TypeDeserializer()


class WalletError(ValueError):
    pass


def number(value):
    if isinstance(value, bool) or not isinstance(value, (int, Decimal)) or value < 0 or int(value) != value:
        raise WalletError('Invalid token number; account needs review')
    return int(value)


def encode(values):
    return {key: SER.serialize(value) for key, value in values.items()}


def decode(values):
    return {key: DES.deserialize(value) for key, value in values.items()}


def enabled(user):
    version = user.get('tokenWalletVersion')
    if version is not None and version != VERSION:
        raise WalletError('Unsupported token wallet version')
    return version == VERSION


def access(user, at):
    if user.get('billingReviewRequired') or user.get('accountDeletionRequestedAt'):
        return False, False
    paid = number(user.get('tokenPaidUntil', 0)) > at
    trial = not paid and number(user.get('tokenTrialUntil', 0)) > at
    return paid, trial


def live_lots(user, at):
    lots = copy.deepcopy(user.get('tokenLots', {}))
    if not isinstance(lots, dict):
        raise WalletError('Invalid wallet')
    if enabled(user) and sum(number(l['remaining']) for l in lots.values()) != number(user.get('tokenBalance', 0)):
        raise WalletError('Token balance changed outside the wallet; account needs review')
    paid, _ = access(user, at)
    result = {}
    for key, lot in lots.items():
        kind = lot.get('kind')
        if kind not in ('trial', 'subscription', 'purchased'):
            raise WalletError('Invalid token kind')
        count = number(lot['remaining'])
        expiry = number(lot.get('expiresAt', 0))
        if kind != 'purchased' and not expiry:
            raise WalletError('Included tokens require an expiry')
        if count and (kind == 'purchased' or expiry > at) and not (kind == 'trial' and paid):
            result[key] = {**lot, 'remaining': count, 'expiresAt': expiry}
    return result


def fields(user, lots, at):
    if len(json.dumps(lots, default=int).encode()) > 100000:
        raise WalletError('Token wallet size requires review')
    # Keep expired subscription lots outside the spendable wallet. A delayed
    # verified renewal can carry them forward; a new subscription cannot.
    archived = copy.deepcopy(user.get('tokenExpiredLots', {}))
    for key, lot in user.get('tokenLots', {}).items():
        if lot['kind'] == 'subscription' and number(lot['expiresAt']) <= at and key not in lots:
            archived[key] = copy.deepcopy(lot)
    for key in lots:
        archived.pop(key, None)
    if len(json.dumps(archived, default=int).encode()) > 100000:
        raise WalletError('Expired token audit requires review')
    totals = {kind: sum(number(l['remaining']) for l in lots.values() if l['kind'] == kind)
              for kind in ('trial', 'subscription', 'purchased')}
    return {'tokenWalletVersion': VERSION,
            'tokenWalletRevision': number(user.get('tokenWalletRevision', 0)) + 1,
            'tokenLots': lots, 'tokenExpiredLots': archived,
            'tokenWalletStartedAt': user.get('tokenWalletStartedAt', at),
            'tokenBalance': sum(totals.values()),
            'trialTokenBalance': totals['trial'], 'subscriptionTokenBalance': totals['subscription'],
            'purchasedTokenBalance': totals['purchased'], 'tokenWalletUpdatedAt': at}


def snapshot(user, at):
    if not enabled(user):
        return {'tokenWalletVersion': 0, 'tokenWalletReviewRequired': True,
                'tokenBalance': number(user.get('tokenBalance', 0))}
    lots = live_lots(user, at)
    f = fields(user, lots, at)
    paid, trial = access(user, at)
    spendable = (f['subscriptionTokenBalance'] + f['purchasedTokenBalance']) if paid else f['trialTokenBalance'] if trial else 0
    return {key: f[key] for key in ('tokenBalance', 'trialTokenBalance', 'subscriptionTokenBalance', 'purchasedTokenBalance')} | {
        'tokenWalletVersion': VERSION, 'tokenWalletReviewRequired': False,
        'spendableTokenBalance': spendable, 'hasActiveSubscription': paid or trial,
        'isFreeTrial': trial, 'purchasedTokensLocked': not paid and f['purchasedTokenBalance'] > 0}


def add(user, grant_key, allocations, at):
    lots = live_lots(user, at)
    archived = fields(user, lots, at)['tokenExpiredLots']
    for index, allocation in enumerate(allocations):
        kind, count, expiry, source = allocation
        count, expiry = number(count), number(expiry)
        if kind not in ('trial', 'subscription', 'purchased') or (kind != 'purchased' and expiry == 0):
            raise WalletError('Invalid allocation')
        if not count:
            continue
        key = hashlib.sha256((grant_key + ':' + str(index)).encode()).hexdigest()
        if key in lots:
            raise WalletError('Grant must be deduplicated in the transaction')
        lots[key] = {'kind': kind, 'remaining': count, 'expiresAt': expiry, 'sourceId': source}
    adjusted = {**user, 'tokenLots': lots, 'tokenExpiredLots': archived, 'tokenBalance': sum(number(l['remaining']) for l in lots.values())}
    return fields(adjusted, live_lots(adjusted, at), at)


def spend(user, at):
    if not enabled(user):
        raise WalletError('Token balance needs migration review')
    paid, trial = access(user, at)
    if not paid and not trial:
        raise WalletError('An active subscription or trial is required')
    lots = live_lots(user, at)
    allowed = ('subscription', 'purchased') if paid else ('trial',)
    candidates = [(allowed.index(l['kind']), l.get('expiresAt', 0), key)
                  for key, l in lots.items() if l['kind'] in allowed]
    if not candidates:
        raise WalletError('No spendable tokens remain')
    key = min(candidates)[2]
    lots[key]['remaining'] -= 1
    lots = {key: lot for key, lot in lots.items() if lot['remaining'] > 0}
    return fields(user, lots, at)


def update_action(table, user, values):
    names = {f'#f{i}': key for i, key in enumerate(values)}
    vals = {f':v{i}': value for i, value in enumerate(values.values())}
    condition = 'attribute_exists(user_id)'
    for i, key in enumerate(('tokenWalletVersion', 'tokenWalletRevision', 'tokenBalance',
                              'tokenPaidUntil', 'tokenTrialUntil', 'billingReviewRequired',
                              'accountDeletionRequestedAt')):
        alias = f'#c{i}'
        names[alias] = key
        if key in user:
            vals[f':c{i}'] = user[key]
            condition += f' AND {alias} = :c{i}'
        else:
            condition += f' AND attribute_not_exists({alias})'
    return {'Update': {'TableName': table, 'Key': encode({'user_id': user['user_id']}),
            'UpdateExpression': 'SET ' + ', '.join(f'#f{i} = :v{i}' for i in range(len(values))),
            'ConditionExpression': condition, 'ExpressionAttributeNames': names,
            'ExpressionAttributeValues': encode(vals)}}


def access_check(table, user, at):
    paid, trial = access(user, at)
    if not paid and not trial:
        raise WalletError('Subscription or trial has expired')
    key = 'tokenPaidUntil' if paid else 'tokenTrialUntil'
    return {'ConditionCheck': {'TableName': table, 'Key': encode({'user_id': user['user_id']}),
            'ConditionExpression': '#v = :v AND #end > :now AND (attribute_not_exists(#review) OR #review = :no) AND attribute_not_exists(accountDeletionRequestedAt)',
            'ExpressionAttributeNames': {'#v': 'tokenWalletVersion', '#end': key, '#review': 'billingReviewRequired'},
            'ExpressionAttributeValues': encode({':v': VERSION, ':now': at, ':no': False})}}


def renew(user, source, period_start, period_end, count, invoice_id, at):
    """Restore only the immediately preceding term of this SAME subscription.

    Call only for a server-verified paid full-cycle invoice. The caller atomically
    records invoice_id with these values, so replay cannot add the allowance twice.
    """
    if period_end <= period_start:
        raise WalletError('Invalid renewal period')
    live_lots(user, at)  # Validate revision-era balance before adjusting lots.
    lots = copy.deepcopy(user.get('tokenLots', {}))
    archived = copy.deepcopy(user.get('tokenExpiredLots', {}))
    for key, lot in list(lots.items()) + list(archived.items()):
        if lot['kind'] == 'subscription' and lot.get('sourceId') == source and number(lot['expiresAt']) == period_start:
            lots[key] = {**lot, 'expiresAt': period_end}
            archived.pop(key, None)
    adjusted = {**user, 'tokenLots': lots, 'tokenExpiredLots': archived,
                'tokenBalance': sum(number(l['remaining']) for l in lots.values())}
    return add(adjusted, 'renewal:' + invoice_id,
               [('subscription', number(count), period_end, source)], at)
