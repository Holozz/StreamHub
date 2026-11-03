"""Prepare isolated test accounts through real Gateway APIs; credentials stay in ignored results.
Usage: python load-tests/prepare-fixtures.py --base-url http://localhost:8089 --users 20
"""
import argparse
import datetime as dt
import json
from pathlib import Path
import secrets
import time
import urllib.error
import urllib.request

parser = argparse.ArgumentParser()
parser.add_argument('--base-url', default='http://localhost:8089')
parser.add_argument('--users', type=int, default=20)
parser.add_argument('--output', default='load-tests/results/fixture.json')
args = parser.parse_args()
run = 'load-' + secrets.token_hex(5)
password = secrets.token_urlsafe(18)

def request(path, body=None, token=None):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    for attempt in range(5):
        req = urllib.request.Request(args.base_url.rstrip('/') + path,
                                     data=None if body is None else json.dumps(body).encode(), headers=headers)
        try:
            with urllib.request.urlopen(req, timeout=10) as response:
                result = json.load(response)
            if not result.get('success'):
                raise RuntimeError(f'API rejected {path}: {result.get("code")}')
            return result['data']
        except urllib.error.HTTPError as error:
            if error.code in (429, 502, 503, 504) and attempt < 4:
                print(f'Retrying {path} after HTTP {error.code}', flush=True)
                time.sleep(max(1, int(error.headers.get('Retry-After', '1'))))
                continue
            details=json.load(error)
            if (path == '/api/v1/auth/register' and error.code == 400
                    and details.get('message') == '用户名已存在'):
                # A timed-out registration may have committed before the retry.
                # Login must prove ownership with this run's random password.
                print('Recovering prepared registration through login', flush=True)
                return request('/api/v1/auth/login', {
                    'username': body['username'], 'password': body['password']})
            raise RuntimeError(f'API HTTP {error.code}: {path}, code={details.get("code")}, message={details.get("message")}') from None
    raise RuntimeError('Retry limit exceeded')

accounts = []
for index in range(args.users + 1):
    print(f'Preparing account {index+1}/{args.users+1}', flush=True)
    account = request('/api/v1/auth/register', {'username': f'{run}-{index}', 'nickname': f'load-{index}', 'password': password})
    accounts.append(account)
    time.sleep(0.15)
anchor, participants = accounts[0], accounts[1:]
room = request('/api/v1/live/rooms', {'title': run, 'category': 'load-test'}, anchor['accessToken'])
request(f'/api/v1/live/rooms/{room["id"]}/start', {}, anchor['accessToken'])
gifts = request('/api/v1/gifts')
gift = min(gifts, key=lambda item: item['price'])
for account in participants:
    request('/api/v1/wallet/recharge', {'bizNo': f'{run}-fund-{account["userId"]}', 'amount': 100_000_000}, account['accessToken'])
now = dt.datetime.now(dt.timezone.utc)
activity = request(f'/api/v1/live/rooms/{room["id"]}/activities', {
    'name': run, 'stock': 5, 'unitPrice': 1,
    'startsAt': (now-dt.timedelta(minutes=1)).isoformat(),
    'endsAt': (now+dt.timedelta(hours=4)).isoformat(),
}, anchor['accessToken'])
request(f'/api/v1/activities/{activity["id"]}/start', {}, anchor['accessToken'])
fixture = {'run': run, 'baseUrl': args.base_url, 'roomId': room['id'], 'activityId': activity['id'],
           'giftCode': gift['code'], 'anchor': anchor, 'participants': participants}
output = Path(args.output)
output.parent.mkdir(parents=True, exist_ok=True)
output.write_text(json.dumps(fixture, indent=2), encoding='utf-8')
print(json.dumps({'fixture': str(output), 'participants': len(participants), 'roomId': room['id'], 'activityId': activity['id']}))
