#!/usr/bin/env python3
"""Builds app/src/main/assets/psa/catalog.json from a PSA-RE checkout (github.com/prototux/PSA-RE, Apache-2.0).

Only READ identifiers go in (KWP 21 <LID> / UDS 22 <DID>): MyDS never writes, codes, resets or tests
actuators. Usage: python3 tools/psa_catalog.py /path/to/PSA-RE
"""
import sys, os, json, glob, yaml

ROOT = sys.argv[1]
OUT = os.path.join(os.path.dirname(__file__), '..', 'app', 'src', 'main', 'assets', 'psa', 'catalog.json')

# DS4 (B75, AEE2010 phase 1), 1.6 e-HDi: the ECUs and the identifiers worth reading.
ECUS = [
    # engine: Continental SID807, PSA KWP on CAN
    dict(key='motor', name='Motor beyni (SID807)', dir='diag/AEE2004.ev/CMM/HDI_SID807', kind='lids',
         ids=['80', 'FE', 'C7', 'CA', 'CB', 'CC', 'CD', 'CE']),
    # body computer, UDS (MyDS's own tests so far got no answer: kept for the probe)
    dict(key='bsi', name='BSI (gövde beyni)', dir='diag/AEE2010.full/BSI/BSI2010', kind='dids',
         ids=['D8E1', 'DBA2', 'DBED', 'DBEE', 'D8D2', 'D8FF', 'D8C4', 'D8C5', 'DA46', 'DA90', 'DA92', 'DA94', 'DA96', 'DA98', 'DB82', 'DB86']),
]
NO = ('VIN', 'NUMSERIE', 'ID_VEHICLE', 'SIGNATURE')   # identifiers of the car itself never leave the unit

def en(x):
    return (x or {}).get('en', '') if isinstance(x, dict) else (x or '')

out = {'source': 'PSA-RE (github.com/prototux/PSA-RE), Apache License 2.0 — read identifiers only', 'ecus': []}
for e in ECUS:
    ecu = yaml.safe_load(open(os.path.join(ROOT, e['dir'], 'ecu.yml')))
    a = ecu['addressing'][0]
    items = []
    for i in e['ids']:
        d = yaml.safe_load(open(os.path.join(ROOT, e['dir'], e['kind'], i + '.yml')))
        if 'write' in d.get('access', '') and d.get('kind') == 'config':
            continue
        ps = []
        for k, v in (d.get('params') or {}).items():
            if v.get('unused') or not v.get('bits') or any(n in k for n in NO):
                continue
            p = {'k': k, 'en': en(v.get('comment')) or k, 'bits': v['bits'], 'type': v.get('type') or 'uint'}
            for f in ('factor', 'offset', 'units'):
                if f in v: p[f] = v[f]
            if e['key'] == 'motor' and i == 'C7':
                p.pop('factor', None)   # this car's SID807 sends plain rpm here (06.12: 776 = idle, same as CB/CC)
            if v.get('values'):
                p['values'] = {str(int(x)): en(t) for x, t in v['values'].items()}
            ps.append(p)
        items.append({'id': i, 'en': en(d.get('display_name')), 'len': d.get('length'), 'params': ps})
    dtcs = {}
    f = os.path.join(ROOT, e['dir'], 'dtcs.yml')
    if os.path.exists(f):
        for code, v in (yaml.safe_load(open(f)) or {}).items():
            t = en((v or {}).get('display_name'))
            if t: dtcs[str(code).split('-')[0]] = t
    out['ecus'].append({'key': e['key'], 'dtcs': dtcs, 'name': e['name'], 'proto': a['protocol'], 'tx': '%03X' % a['request_id'], 'rx': '%03X' % a['response_id'], 'items': items})

json.dump(out, open(OUT, 'w'), ensure_ascii=False, separators=(',', ':'))
print(OUT, os.path.getsize(OUT), 'bytes', sum(len(i['params']) for e in out['ecus'] for i in e['items']), 'values')
