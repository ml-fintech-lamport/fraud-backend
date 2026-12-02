"""One isolated cross-service smoke scenario. Requires built root Compose images.

Creates its own Compose project/volumes, uses test-only model/threshold/comment fixtures,
and removes only that project in finally. Existing development databases are untouched.
"""
import base64
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
import uuid

ROOT = Path(__file__).resolve().parents[1]
PROJECT = 'antifraud-http-check-' + uuid.uuid4().hex[:10]
SERVICES = {'api-gateway': 8080, 'auth-service': 8084, 'customer-service': 8083,
            'transaction-service': 8081, 'risk-management-service': 8082, 'ml-service': 8000,
            'audit-service': 8085, 'notification-service': 8086}
ENV = dict(line.split('=', 1) for line in (ROOT / '.env').read_text().splitlines()
           if '=' in line and not line.startswith('#'))
TRACE = 'integration-' + uuid.uuid4().hex
HTTP = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def request(base, method, path, body=None, token=None, key=None, expected=200):
    headers = {'X-Trace-Id': TRACE, 'Content-Type': 'application/json'}
    if token: headers['Authorization'] = 'Bearer ' + token
    if key: headers['Idempotency-Key'] = key
    req = urllib.request.Request(base + path, data=None if body is None else json.dumps(body).encode(),
                                 headers=headers, method=method)
    try:
        response = HTTP.open(req, timeout=15)
    except urllib.error.HTTPError as exc:
        response = exc
    with response:
        status, raw, returned_trace = response.status, response.read(), response.headers.get('X-Trace-Id')
    allowed = expected if isinstance(expected, tuple) else (expected,)
    assert status in allowed, f'{method} {path}: expected {expected}, got {status}'
    data = json.loads(raw) if raw else None
    if path.startswith(('/api/', '/internal/')):
        assert returned_trace == TRACE, f'Trace lost at {path}'
    if status >= 400:
        assert data['status'] == status and data['traceId'] == TRACE
        assert all(name in data for name in ('timestamp', 'error', 'message', 'path', 'details'))
    return data


def signed_token(claims, kid='k1'):
    def encode(value):
        return base64.urlsafe_b64encode(json.dumps(value, separators=(',', ':')).encode()).rstrip(b'=')
    message = encode({'alg': 'RS256', 'typ': 'JWT', 'kid': kid}) + b'.' + encode(claims)
    signature = subprocess.check_output(['openssl', 'dgst', '-sha256', '-sign',
                                         str(ROOT / '.secrets/jwt/k1-private.pem')], input=message)
    return (message + b'.' + base64.urlsafe_b64encode(signature).rstrip(b'=')).decode()


def eventually(check, message, timeout=50):
    deadline = time.monotonic() + timeout
    while not check():
        if time.monotonic() >= deadline:
            raise AssertionError(message)
        time.sleep(0.3)


def check_event_services(addresses, gateway, admin, analyst, system, case, sql):
    audit = '/api/v1/audit'
    notes = '/api/v1/notifications'
    request(gateway, 'GET', audit, token=analyst, expected=403)
    request(addresses['audit-service'], 'GET', audit, token=analyst, expected=403)
    request(gateway, 'GET', notes, token=system, expected=403)
    request(gateway, 'GET', audit + '?from=2026-11-02T00:00:00Z&to=2026-11-01T00:00:00Z', token=admin, expected=400)
    profile = lambda: request(gateway, 'GET', '/api/v1/customers/C-1/risk-profile', token=analyst)
    eventually(lambda: profile()['transactionCount'] == 3, 'Customer profile did not receive the three evaluations')
    current = profile()
    assert current['alertCount'] == 2 and current['riskLevel'] == 'MEDIUM', current
    eventually(lambda: request(gateway, 'GET', audit+'?transactionId=reviewed', token=admin)['totalElements'] == 2,
               'Missing review history')
    history = request(gateway, 'GET', audit+'/transactions/reviewed', token=admin)
    assert [row['action'] for row in history] == ['TRANSACTION_EVALUATED','REVIEW_COMPLETED']
    assert history[1]['details']['case_id'] == case and 'features' not in history[0]['details']
    for action in ('RULES_CHANGED', 'CUSTOMER_CREATED', 'USER_CREATED'):
        eventually(lambda: request(gateway, 'GET', audit+'?action='+action, token=admin)['totalElements'] > 0,
                   'Missing audit action ' + action)
    assert '@' not in json.dumps(request(gateway, 'GET', audit+'?action=USER_CREATED', token=admin))
    eventually(lambda: request(gateway, 'GET', notes, token=analyst)['totalElements'] == 2, 'Missing dashboard notifications')
    review = request(gateway, 'GET', notes+'?type=REVIEW&unread=true', token=analyst)['content'][0]
    assert review['caseId'] == case and review['status'] == 'SENT'
    for identity in (analyst,admin):
        assert request(gateway, 'PATCH', notes+'/'+str(review['id'])+'/read', token=identity)['read']
    assert request(gateway, 'GET', notes+'/unread-count', token=admin)['count'] == 1
    hook = addresses['notification-service']
    event = {'status':'firing','fingerprint':'aabbccdd','startsAt':'2026-11-01T00:00:00Z',
             'labels':{'alertname':'QueueLag'},'annotations':{'summary':'Queue lag'}}
    request(hook, 'POST', '/internal/alerts', {'alerts':[event]}, expected=401)
    for status in ('resolved','firing','firing'):
        request(hook, 'POST', '/internal/alerts', {'alerts':[{**event,'status':status}]},
                token=ENV['ALERT_WEBHOOK_TOKEN'], expected=204)
    assert request(gateway, 'GET', notes+'?type=SYSTEM', token=admin)['totalElements'] == 1
    # Only in this disposable project: replay the original durable envelopes, preserving event IDs.
    sql('risk_db', "UPDATE outbox_events SET published_at=NULL")
    marker = {'transactionId':'redelivery-marker','customerId':'C-1','amount':42,'currency':'MAD',
              'timestamp':'2026-11-07T12:00:00Z','features':{'probability':0.1,'uncertainty':0.1}}
    request(gateway, 'POST', '/api/v1/transactions/evaluate', marker, token=system, key='redelivery-marker')
    eventually(lambda: profile()['transactionCount'] == 4 and
               request(gateway,'GET',audit+'?transactionId=redelivery-marker',token=admin)['totalElements'] == 1 and
               sql('risk_db','SELECT count(*) FROM outbox_events WHERE published_at IS NULL') == '0',
               'Outbox replay did not drain')
    assert profile()['alertCount'] == 2
    assert request(gateway, 'GET', notes+'?type=REVIEW', token=admin)['totalElements'] == 1
    assert request(gateway, 'GET', audit+'?transactionId=reviewed', token=admin)['totalElements'] == 2


def verify_flow(addresses, sql, console=False):
    gateway = addresses['api-gateway']
    def login(email, variable):
        return request(gateway, 'POST', '/api/v1/auth/login',
                       {'email': email, 'password': ENV[variable]})['accessToken']
    admin = login('admin@bank.internal', 'BOOTSTRAP_ADMIN_PASSWORD')
    system = login('system@bank.internal', 'BOOTSTRAP_SYSTEM_PASSWORD')
    analyst = login('analyst1@bank.internal', 'BOOTSTRAP_ANALYST_PASSWORD')
    other = login('analyst2@bank.internal', 'BOOTSTRAP_ANALYST_PASSWORD')
    request(gateway, 'GET', '/api/v1/transactions', expected=401)
    request(gateway, 'GET', '/api/v1/transactions', token=system, expected=403)
    request(gateway, 'POST', '/internal/alerts', {}, token=admin, expected=404)
    for path in ('/internal/risk/assess', '/internal/auth/service-token'):
        request(gateway, 'GET', path, token=admin, expected=403)
    # Check service-side verification directly, independently of gateway validation.
    claims = {'iss': 'fraud-auth', 'aud': 'fraud-platform', 'sub': '1', 'role': 'ADMIN', 'exp': int(time.time()) + 600}
    invalid = [signed_token({**claims, 'iss': 'wrong'}), signed_token({**claims, 'aud': 'wrong'}),
               signed_token({**claims, 'exp': int(time.time()) - 300}), signed_token(claims, 'unknown'),
               signed_token({k: v for k, v in claims.items() if k != 'exp'})]
    for service, path in [('transaction-service', '/api/v1/transactions'), ('risk-management-service', '/api/v1/decision-rules'),
                          ('audit-service','/api/v1/audit'), ('notification-service','/api/v1/notifications')]:
        request(addresses[service], 'GET', path, expected=401)
        for token in invalid: request(addresses[service], 'GET', path, token=token, expected=401)
    request(addresses['risk-management-service'], 'POST', '/internal/risk/assess', {}, token=system, expected=403)
    request(gateway, 'POST', '/api/v1/customers', {'customerId': 'C-1', 'fullName': 'Integration Fixture',
            'country': 'MA', 'segment': 'RETAIL'}, token=admin, expected=201)
    request(gateway, 'GET', '/api/v1/customers/C-1', token=system, expected=403)
    def body(id, probability=0.1, uncertainty=0.1):
        return {'transactionId': id, 'customerId': 'C-1', 'amount': 42, 'currency': 'MAD',
                'timestamp': '2026-11-07T12:00:00Z', 'features': {'probability': probability, 'uncertainty': uncertainty}}
    def evaluate(data, expected=200, key=None):
        return request(gateway, 'POST', '/api/v1/transactions/evaluate', data, token=system,
                       key=key or data['transactionId'], expected=expected)
    request(gateway, 'POST', '/api/v1/transactions/evaluate', body('wrong-role'), token=analyst, key='wrong-role', expected=403)
    invalid_body = body('invalid'); invalid_body['amount'] = -1
    error = evaluate(invalid_body, expected=400)
    assert any('amount' in field for field in error['details'])
    evaluate({**body('absent'), 'customerId': 'C-999'}, expected=422)
    request(gateway, 'GET', '/api/v1/transactions/absent', token=admin, expected=404)
    service_token = request(addresses['auth-service'], 'POST', '/internal/auth/service-token',
        {'clientId': 'transaction-service@service.internal', 'clientSecret': ENV['BOOTSTRAP_SERVICE_TRANSACTION_PASSWORD']})['accessToken']
    request(addresses['customer-service'], 'GET', '/api/v1/customers/C-999', token=service_token, expected=404)
    evaluate(body('resume-no-rules'), expected=503)
    request(gateway, 'PUT', '/api/v1/decision-rules', {'probabilityThreshold': 0.8, 'uncertaintyThreshold': 0.25}, token=analyst, expected=403)
    request(gateway, 'PUT', '/api/v1/decision-rules', {'probabilityThreshold': 0.8, 'uncertaintyThreshold': 0.25}, token=admin)
    approved = evaluate(body('resume-no-rules'))
    assert approved['decision'] == 'APPROVE'
    assert evaluate(body('resume-no-rules')) == approved
    evaluate({**body('resume-no-rules'), 'amount': 43}, expected=409)
    assert evaluate(body('blocked', 0.9))['decision'] == 'BLOCK'
    reviewed = evaluate(body('reviewed', 0.99, 0.5))
    assert reviewed['decision'] == 'REVIEW' and reviewed['reason'] == 'HIGH_UNCERTAINTY'
    history = request(gateway, 'GET', '/api/v1/decision-rules?size=1', token=analyst)
    assert history['active']['version'] == 1 and history['totalElements'] == 1
    transactions = request(gateway, 'GET', '/api/v1/transactions?status=EVALUATED&customerId=C-1&size=1', token=admin)
    assert transactions['totalElements'] == 2 and len(transactions['content']) == 1
    request(gateway, 'GET', '/api/v1/transactions?size=101', token=admin, expected=400)
    page = request(gateway, 'GET', '/api/v1/review-cases?status=OPEN', token=analyst)
    case = next(c for c in page['content'] if c['transactionId'] == 'reviewed')['id']
    request(gateway, 'POST', f'/api/v1/review-cases/{case}/claim', token=admin, expected=403)
    request(gateway, 'POST', f'/api/v1/review-cases/{case}/claim', token=analyst)
    closure = {'finalDecision': 'APPROVED', 'comment': 'CUSTOMER_CONFIRMED'}
    request(gateway, 'PUT', f'/api/v1/review-cases/{case}', closure, token=other, expected=403)
    closed = request(gateway, 'PUT', f'/api/v1/review-cases/{case}', closure, token=analyst)
    assert closed == request(gateway, 'PUT', f'/api/v1/review-cases/{case}', closure, token=analyst)
    assert sql('risk_db', "SELECT count(*) FROM outbox_events WHERE routing_key='review.completed'") == '1'
    assert sql('risk_db', "SELECT count(*) FROM outbox_events WHERE payload->>'trace_id' <> '" + TRACE + "'") == '0'
    deadline = time.monotonic() + 20
    while True:
        finalized = request(gateway, 'GET', '/api/v1/transactions/reviewed', token=admin)
        if finalized['status'] == 'FINALIZED': break
        assert time.monotonic() < deadline, 'Review event did not finalize the transaction'
        time.sleep(0.25)
    assert finalized['review']['finalDecision'] == 'APPROVED' and finalized['review']['caseId'] == case
    assert finalized['assessment'] == reviewed and evaluate(body('reviewed', 0.99, 0.5)) == reviewed
    assert sql('transaction_db', 'SELECT count(*) FROM processed_events') == '1'
    check_event_services(addresses, gateway, admin, analyst, system, case, sql)
    print('PASS: JWT roles, APPROVE/BLOCK/REVIEW, replay, customer profile, audit, notification, webhook and broker-driven FINALIZED.', flush=True)
    if console:
        simulator = '/api/v1/simulator'
        for identity in (system, analyst):
            request(gateway, 'GET', simulator + '/capabilities', token=identity, expected=403)
            request(addresses['simulator-control'], 'GET', simulator + '/capabilities', token=identity, expected=403)
        for invalid_token in invalid:
            request(addresses['simulator-control'], 'GET', simulator + '/capabilities', token=invalid_token, expected=401)
        capability = request(gateway, 'GET', simulator + '/capabilities', token=admin)
        assert capability['datasetReady'] and capability['sampleCount'] == 2
        manual = request(gateway, 'POST', simulator + '/transactions', {'customerId':'C-1','sampleId':1}, token=admin)
        assert manual['decision'] == 'APPROVE' and manual['groundTruth'] == 'LEGIT' and manual['servedBy']
        assert 'features' not in manual and 'accessToken' not in manual
        known = request(gateway, 'POST', simulator + '/known-cases/replay/run', token=admin)
        assert known['comparison'] == 'PASS'
        request(gateway, 'POST', '/api/v1/customers', {'customerId':'C-0001','fullName':'Simulator test fixture','country':'MA','segment':'RETAIL'}, token=admin, expected=201)
        run = request(gateway, 'POST', simulator + '/runs', {'scenario':'custom','duration':1,'rate':2,'fraudRatio':0,'duplicateRatio':1,'customerCount':1}, token=admin, expected=202)
        request(gateway, 'POST', simulator + '/runs', {}, token=admin, expected=409)
        deadline = time.monotonic() + 30
        while True:
            report = request(gateway, 'GET', simulator + '/runs/' + run['runId'], token=admin)
            if report['status'] != 'RUNNING': break
            assert time.monotonic() < deadline, 'Simulator run did not finish'
            time.sleep(.25)
        assert report['status'] == 'COMPLETED' and report['identicalReplays'] == 2 and report['requests'] == 4
        assert request(gateway, 'GET', simulator + '/runs/' + run['runId'] + '/report', token=admin)['requests'] == 4
        print('PASS: simulator gateway/direct ADMIN security, server-side SYSTEM manual submission, known replay and automatic report.', flush=True)
    return gateway, admin, approved, body, evaluate


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--review-only', action='store_true',
                        help='Verify the authenticated review flow, then skip the service-outage scenarios.')
    parser.add_argument('--console', action='store_true', help='Also verify the simulator control API with synthetic test-only data.')
    args = parser.parse_args()
    # Docker Desktop shares the project tree but may reject arbitrary /tmp mounts.
    with tempfile.TemporaryDirectory(prefix=PROJECT, dir=ROOT / '.secrets' if args.console else None) as temporary:
        override = Path(temporary) / 'compose.yaml'
        lines = ['services:', '  postgres:', '    ports: !override []', '  rabbitmq:', '    ports: !override []']
        services = dict(SERVICES)
        if args.console:
            services['simulator-control'] = 8087
            data_dir = Path(temporary) / 'data'
            data_dir.mkdir()
            (data_dir / 'feature_schema.json').write_text(json.dumps({'features':['probability','uncertainty']}))
            (data_dir / 'sample_transactions.jsonl').write_text('\n'.join(json.dumps(row) for row in [
                {'id':1,'amount':42,'features':{'probability':0.1,'uncertainty':0.1},'label':0},
                {'id':2,'amount':42,'features':{'probability':0.9,'uncertainty':0.1},'label':1}])+'\n')
            (data_dir / 'known_cases.json').write_text(json.dumps({'modelVersion':None,'rulesVersion':None,
                'cases':[{'id':'replay','sampleId':1,'customerId':'C-1','kind':'replay','expected':{'httpStatus':200,'decision':'APPROVE'}}]}))
        for service, port in services.items():
            lines.extend([f'  {service}:', f'    image: antifraud-local-{service}', '    ports: !override',
                          f'      - "127.0.0.1::{port}"'])
            if service == 'api-gateway':
                lines.append('      - "127.0.0.1::9090"')
                lines.extend(['    environment:', '      LOGIN_RATE_LIMIT_PER_MINUTE: "100"'])
            if service == 'risk-management-service':
                lines.extend(['    environment:', '      REVIEW_ALLOWED_COMMENTS: CUSTOMER_CONFIRMED,FRAUD_CONFIRMED',
                              '      OUTBOX_ENABLED: "true"', '      OUTBOX_ROUTING_KEYS: review.completed,transaction.evaluated,transaction.blocked,transaction.review,rules.changed'])
            if service == 'transaction-service':
                lines.extend(['    environment:', '      REVIEW_CONSUMER_ENABLED: "true"'])
            if service in ('auth-service', 'customer-service'):
                lines.extend(['    environment:', '      IMPORTED_OUTBOX_ENABLED: "true"'])
            if service == 'customer-service':
                lines.extend(['      CUSTOMER_PROFILE_CONSUMER_ENABLED: "true"', '      RISK_MEDIUM_THRESHOLD: "2"'])
            if service in ('audit-service', 'notification-service'):
                lines.append('    environment:')
            if service == 'ml-service':
                fixture = ROOT / 'scripts/fixtures/integration_predictor.py'
                lines.extend(['    environment:', '      MODEL_ADAPTER: integration_predictor:load', '    volumes:',
                              f'      - "{fixture}:/app/integration_predictor.py:ro"'])
            if service == 'simulator-control':
                lines.extend(['    profiles: !override [apps]', '    volumes:', f'      - "{data_dir}:/data:ro"'])
            if service not in ('ml-service','simulator-control'):
                # Bound the isolated stack so it can coexist with local apps on small Docker VMs.
                lines.append('      JAVA_TOOL_OPTIONS: "-Xms32m -Xmx128m -XX:MaxMetaspaceSize=128m '
                             '-XX:ReservedCodeCacheSize=32m -XX:MaxDirectMemorySize=32m '
                             '-Xss512k -XX:+UseSerialGC -XX:ActiveProcessorCount=2"')
        override.write_text('\n'.join(lines) + '\n')
        command = ['docker', 'compose', '-p', PROJECT, '-f', str(ROOT / 'compose.yaml'),
                   '-f', str(override), '--profile', 'apps']
        def compose(*args, capture=False):
            result = subprocess.run(command + list(args), cwd=ROOT, check=False,
                                    stdout=subprocess.PIPE if capture else subprocess.DEVNULL,
                                    stderr=subprocess.PIPE)
            if result.returncode:
                raise RuntimeError('Compose ' + args[0] + ' failed: ' + result.stderr.decode())
            return result.stdout.decode().strip() if capture else None
        def sql(database, query):
            return compose('exec', '-T', 'postgres', 'psql', '-U', 'postgres', '-d', database,
                           '-tAc', query, capture=True).strip()
        def ready(base, path='/actuator/health/readiness'):
            deadline = time.monotonic() + 150
            while time.monotonic() < deadline:
                try:
                    with HTTP.open(base + path, timeout=2) as response:
                        if response.status == 200: return
                except (OSError, urllib.error.URLError): pass
                time.sleep(1)
            raise AssertionError(f'Service not ready: {base}')
        try:
            print('Starting isolated HTTP integration stack (including audit and notification).', flush=True)
            compose('up', '-d', '--wait', 'postgres', 'rabbitmq')
            # Exercise the same durable topology and producer routing as normal Compose.
            compose('up', '-d', '--no-build')
            addresses = {s: 'http://' + compose('port', s, str(p), capture=True) for s, p in services.items()}
            for s, base in addresses.items():
                if s == 'api-gateway': base = 'http://' + compose('port', s, '9090', capture=True)
                ready(base, '/ready' if s == 'ml-service' else '/health' if s == 'simulator-control' else '/actuator/health/readiness')
            gateway, admin, approved, body, evaluate = verify_flow(addresses, sql, args.console)
            if args.review_only:
                return
            compose('stop', 'ml-service')
            fallback = evaluate(body('fallback'))
            assert fallback['reason'] == 'FALLBACK' and fallback['fraudProbability'] is None and fallback['uncertainty'] is None
            compose('stop', 'customer-service')
            assert evaluate(body('resume-no-rules')) == approved
            assert evaluate(body('customer-down'), expected=503)['error'] == 'CUSTOMER_UNAVAILABLE'
            request(gateway, 'GET', '/api/v1/transactions/customer-down', token=admin, expected=404)
            compose('start', 'customer-service')
            addresses['customer-service'] = 'http://' + compose('port', 'customer-service', '8083', capture=True)
            ready(addresses['customer-service'])
            # Readiness/direct HTTP do not prove that transaction's pooled client/DNS has
            # recovered after a container restart. Retry at the caller boundary, preserving
            # normal application budgets and a stable idempotency key, before the next outage.
            deadline = time.monotonic() + 60
            while True:
                recovered = evaluate(body('customer-recovered'), expected=(200, 503))
                if 'decision' in recovered:
                    assert recovered['reason'] == 'FALLBACK'
                    break
                assert recovered['error'] == 'CUSTOMER_UNAVAILABLE', recovered['error']
                assert time.monotonic() < deadline, 'Transaction-to-customer lookup did not recover'
                time.sleep(1)
            compose('stop', 'risk-management-service')
            risk_error = evaluate(body('risk-down'), expected=503)
            assert risk_error['error'] == 'RISK_UNAVAILABLE', risk_error['error']
            assert request(gateway, 'GET', '/api/v1/transactions/risk-down', token=admin)['status'] == 'RECEIVED'
            compose('start', 'risk-management-service')
            addresses['risk-management-service'] = 'http://' + compose('port', 'risk-management-service', '8082', capture=True)
            ready(addresses['risk-management-service'])
            deadline = time.monotonic() + 60
            while True:
                resumed = evaluate(body('risk-down'), expected=(200, 503))
                if 'decision' in resumed:
                    assert resumed['reason'] == 'FALLBACK'
                    break
                assert resumed['error'] == 'RISK_UNAVAILABLE', resumed['error']
                assert time.monotonic() < deadline, 'Transaction-to-risk call did not recover'
                time.sleep(1)
            compose('stop', 'auth-service')
            assert request(gateway, 'GET', '/api/v1/transactions/resume-no-rules', token=admin)['assessment'] == approved
            assert evaluate(body('cached-service-token'))['reason'] == 'FALLBACK'
            assert sql('risk_db', "SELECT count(*) FROM risk_decisions WHERE transaction_id='resume-no-rules'") == '1'
            assert sql('transaction_db', "SELECT count(*) FROM transactions WHERE transaction_id IN ('invalid','absent','customer-down','wrong-role')") == '0'
            print('PASS: ML fallback, customer outage/replay, risk outage/resumption, offline JWT and cached SERVICE token.', flush=True)
        except Exception:
            log = ROOT / '.secrets/http-integration-failure.log'
            log.write_text(compose('logs', '--no-color', capture=True))
            log.chmod(0o600)
            print('Failure logs saved under .secrets/http-integration-failure.log.', flush=True)
            raise
        finally:
            compose('down', '--volumes', '--remove-orphans')
            print('Removed only the isolated integration stack and its test volumes.', flush=True)


if __name__ == '__main__':
    main()
