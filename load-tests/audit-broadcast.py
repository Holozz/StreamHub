"""Reconcile --console-output logs from separate publisher/receiver k6 runs (AUDIT=1).
Usage: python load-tests/audit-broadcast.py publisher.log receiver.log
Run with synchronized clocks; timestamps select only receiver's connected interval.
"""
import json
import sys
import argparse

parser=argparse.ArgumentParser()
parser.add_argument('--legacy-open-intervals',action='store_true',help='Reproduce historical TCP-open audits; not business-ready intervals')
parser.add_argument('logs',nargs='+')
args=parser.parse_args()

events = []
for path in args.logs:
    for line in open(path, encoding='utf-8'):
        # k6 console-output plain JSON messages, or a raw JSON line extracted from its JSON logging.
        start, end = line.find('{'), line.rfind('}')
        if start < 0:
            continue
        try:
            event = json.loads(line[start:end + 1])
            if isinstance(event.get('msg'), str):
                event = json.loads(event['msg'])
            if event.get('audit'):
                events.append(event)
        except (ValueError, TypeError):
            continue
accepted = {}
for e in events:
    if e['audit'] == 'accepted' and e['role'] == 'publisher':
        accepted[(e['run'], e['room'], e['id'])] = e
missing = 0
boundary='open' if args.legacy_open_intervals else 'ready'
if args.legacy_open_intervals:
    print('Legacy mode: TCP-open timestamps include time before application admission.',file=sys.stderr)
receivers = [e for e in events if e['audit'] == boundary and e['role'] == 'receiver']
if not receivers or not accepted:
    raise SystemExit('Audit invalid: no business-ready receiver intervals or no publisher-confirmed accepted messages')
for opened in receivers:
    interval = [e for e in events if e.get('run') == opened['run'] and e.get('receiver') == opened['receiver']
                and e.get('role') == 'receiver' and e.get('room') == opened['room'] and e['at'] >= opened['at']]
    closed = [e['at'] for e in interval if e['audit'] == 'close']
    if not closed:
        raise SystemExit('Audit incomplete: receiver close marker missing')
    finish = min(closed)
    # Exclude the final 1s to let in-flight deliveries finish before the receiver closes.
    expected = {key for key,e in accepted.items() if key[0] == opened['run'] and key[1] == opened['room']
                and opened['at'] <= e['sentAt'] < finish - 1000}
    observed = {(e['run'],e['room'],e['id']) for e in interval if e['audit'] == 'message' and e['at'] <= finish}
    lost = len(expected - observed)
    missing += lost
    print(json.dumps({'receiver':opened['receiver'],'expected':len(expected),'observed':len(expected & observed),'missing':lost}))
raise SystemExit(1 if missing else 0)
