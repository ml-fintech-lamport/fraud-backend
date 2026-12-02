"""Standard-library HTTP client with per-thread connections and serialized login."""
import http.client
import json
import threading
import time
import uuid
from urllib.parse import urlsplit
from .data import SimulationError


class PlatformClient:
    def __init__(self, gateway, username, password, timeout=5):
        url = urlsplit(gateway)
        if url.scheme not in ('http', 'https') or not url.hostname or url.query or url.fragment or url.username:
            raise ValueError('Gateway must be an HTTP(S) origin')
        self.url, self.username, self.password, self.timeout = url, username, password, timeout
        self.local, self.lock, self.token, self.expires = threading.local(), threading.Lock(), '', 0

    def _request(self, method, path, body=None, token=None, key=None, trace=None):
        connection = getattr(self.local, 'connection', None)
        if connection is None:
            cls = http.client.HTTPSConnection if self.url.scheme == 'https' else http.client.HTTPConnection
            connection = self.local.connection = cls(self.url.hostname, self.url.port, timeout=self.timeout)
        headers = {'Content-Type': 'application/json', 'X-Trace-Id': trace or uuid.uuid4().hex}
        if token: headers['Authorization'] = 'Bearer ' + token
        if key: headers['Idempotency-Key'] = key
        start = time.monotonic()
        try:
            connection.request(method, self.url.path.rstrip('/') + path, None if body is None else json.dumps(body, allow_nan=False), headers)
            response = connection.getresponse()
            raw = response.read(1024 * 1024 + 1)
            if len(raw) > 1024 * 1024:
                raise ValueError('Oversized response')
            content = json.loads(raw) if raw else {}
            if not isinstance(content, dict):
                raise ValueError('Expected an object response')
            return response.status, content, dict((k.lower(), v) for k, v in response.getheaders()), (time.monotonic() - start) * 1000
        except (OSError, http.client.HTTPException, ValueError):
            connection.close()
            self.local.connection = None
            return 0, {'error': 'TRANSPORT_ERROR', 'message': 'Platform did not return a valid response.'}, {}, (time.monotonic() - start) * 1000

    def authenticate(self, stale=None):
        with self.lock:
            if self.token and time.monotonic() < self.expires and (stale is None or stale != self.token):
                return self.token
            if not self.username or not self.password:
                raise SimulationError('Simulator SYSTEM credentials are not configured.', 503, 'SIMULATOR_UNAVAILABLE')
            status, data, _, _ = self._request('POST', '/api/v1/auth/login', {'email': self.username, 'password': self.password})
            if status != 200 or not data.get('accessToken'):
                raise SimulationError('Simulator authentication is unavailable.', 503, 'AUTH_UNAVAILABLE')
            self.token = data['accessToken']
            self.expires = time.monotonic() + max(1, float(data.get('expiresIn', 60)) - 15)
            return self.token

    def request(self, method, path, body=None, key=None, trace=None):
        token = self.authenticate()
        result = self._request(method, path, body, token, key, trace)
        if result[0] == 401:
            result = self._request(method, path, body, self.authenticate(stale=token), key, trace)
        return result

    def evaluate(self, payload, truth='UNKNOWN', adjusted=False):
        trace = uuid.uuid4().hex
        start = time.monotonic()
        try:
            status, data, headers, _ = self.request('POST', '/api/v1/transactions/evaluate', payload,
                                                   key=payload['transactionId'], trace=trace)
        except SimulationError as exc:
            status, data, headers = exc.status, {'error': exc.code, 'message': str(exc)}, {}
        if status == 200 and (data.get('decision') not in ('APPROVE','BLOCK','REVIEW') or data.get('transactionId') != payload['transactionId']):
            status, data = 502, {'error':'INVALID_PLATFORM_RESPONSE'}
        # Explicit allowlist: never return raw request features, auth bodies or arbitrary backend fields.
        result = {k: data.get(k) for k in ('decision', 'reason', 'fraudProbability', 'uncertainty', 'modelVersion')} if status == 200 else {
            'error': str(data.get('error', 'PLATFORM_ERROR'))[:100], 'message': 'Platform rejected or could not evaluate this transaction.'}
        result.update(transactionId=payload['transactionId'], httpStatus=status, latencyMs=round((time.monotonic()-start)*1000, 2),
                      traceId=headers.get('x-trace-id', trace), servedBy=headers.get('x-served-by'), groundTruth=truth,
                      featuresAdjusted=adjusted, verdict=verdict(truth, result.get('decision')))
        if headers.get('retry-after', '').isdigit(): result['retryAfter'] = int(headers['retry-after'])
        return result


def verdict(truth, decision):
    return {('FRAUD','BLOCK'):'FRAUD_BLOCKED', ('FRAUD','REVIEW'):'FRAUD_REVIEWED', ('FRAUD','APPROVE'):'FRAUD_MISSED',
            ('LEGIT','APPROVE'):'LEGIT_APPROVED', ('LEGIT','REVIEW'):'LEGIT_REVIEWED', ('LEGIT','BLOCK'):'LEGIT_BLOCKED'}.get((truth,decision),'UNKNOWN')
