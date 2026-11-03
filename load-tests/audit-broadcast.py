"""Reconcile --console-output logs from separate publisher/receiver k6 runs (AUDIT=1).
Usage: python load-tests/audit-broadcast.py publisher.log receiver.log
Run with synchronized clocks; timestamps select only receiver's connected interval.
"""
import json
import sys
import argparse
from bisect import bisect_right
from collections import defaultdict

parser=argparse.ArgumentParser()
parser.add_argument('--legacy-open-intervals',action='store_true',help='Reproduce historical TCP-open audits; not business-ready intervals')
parser.add_argument('logs',nargs='+')
args=parser.parse_args()

def events(wanted):
    for path in args.logs:
        with open(path, encoding='utf-8') as stream:
            for line in stream:
                if not any(kind in line for kind in wanted):
                    continue
                start, end = line.find('{'), line.rfind('}')
                if start < 0:
                    continue
                try:
                    event = json.loads(line[start:end + 1])
                    if isinstance(event.get('msg'), str):
                        event = json.loads(event['msg'])
                    if event.get('audit') in wanted:
                        yield event
                except (ValueError, AttributeError):
                    continue


def receiver_key(e):
    return e['run'], e['room'], e['receiver']


accepted, closes = defaultdict(dict), defaultdict(list)
boundary='open' if args.legacy_open_intervals else 'ready'
if args.legacy_open_intervals:
    print('Legacy mode: TCP-open timestamps include time before application admission.',file=sys.stderr)
receivers = []
for e in events({'accepted',boundary,'close'}):
    if e['audit'] == 'accepted' and e['role'] == 'publisher':
        accepted[e['run'],e['room']][e['id']] = e['sentAt']
    elif e['role'] == 'receiver':
        if e['audit'] == boundary:
            receivers.append(e)
        elif e['audit'] == 'close':
            closes[receiver_key(e)].append(e['at'])
if not receivers or not accepted:
    raise SystemExit('Audit invalid: no business-ready receiver intervals or no publisher-confirmed accepted messages')

windows = defaultdict(list)
totals = []
for opened in receivers:
    key = receiver_key(opened)
    start = opened['at']
    closed = [at for at in closes[key] if at >= start]
    if not closed:
        raise SystemExit('Audit incomplete: receiver close marker missing')
    finish = min(closed)
    # Exclude the final 1s to let in-flight deliveries finish before the receiver closes.
    remaining = {identifier for identifier,sent in accepted[key[:2]].items() if start <= sent < finish-1000}
    windows[key].append((start,finish,remaining))
    totals.append((opened['receiver'],len(remaining),remaining))
for sessions in windows.values():
    sessions.sort(key=lambda window: window[0])
starts = {key:[window[0] for window in sessions] for key,sessions in windows.items()}
for e in events({'message'}):
    if e['role'] != 'receiver':
        continue
    key = receiver_key(e)
    if key not in starts:
        continue
    index = bisect_right(starts[key],e['at'])-1
    # Adjacent sessions can share a millisecond timestamp. Count only
    # sessions containing the receipt, including that boundary.
    for start,finish,remaining in reversed(windows[key][:index+1]):
        if e['at'] > finish:
            break
        remaining.discard(e['id'])
missing = 0
for receiver,expected,remaining in totals:
    lost = len(remaining)
    missing += lost
    print(json.dumps({'receiver':receiver,'expected':expected,'observed':expected-lost,'missing':lost}))
raise SystemExit(1 if missing else 0)
