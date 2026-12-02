"""Add missing local credentials and generate an independent development signing key."""
import os
import base64
import hashlib
import json
import secrets
import subprocess
from pathlib import Path

root = Path(__file__).resolve().parents[1]
values = {
    **{key: secrets.token_urlsafe(32) for key in (
        'POSTGRES_ADMIN_PASSWORD', 'TRANSACTION_DB_PASSWORD', 'RISK_DB_PASSWORD',
        'AUTH_DB_PASSWORD', 'CUSTOMER_DB_PASSWORD', 'RABBITMQ_PASSWORD',
        'AUDIT_DB_PASSWORD', 'AUDIT_OWNER_PASSWORD', 'NOTIFICATION_DB_PASSWORD', 'BACKUP_DB_PASSWORD',
        'AUDIT_RABBIT_PASSWORD', 'NOTIFICATION_RABBIT_PASSWORD', 'ALERT_WEBHOOK_TOKEN',
        'AUTH_RABBIT_PASSWORD', 'CUSTOMER_RABBIT_PASSWORD', 'TRANSACTION_RABBIT_PASSWORD', 'RISK_RABBIT_PASSWORD',
        'BOOTSTRAP_SYSTEM_PASSWORD', 'BOOTSTRAP_ANALYST_PASSWORD', 'BOOTSTRAP_ADMIN_PASSWORD',
        'BOOTSTRAP_SERVICE_TRANSACTION_PASSWORD')},
    'RABBITMQ_USER': 'fraud_local', 'MODEL_ADAPTER': '',
    'LOCAL_UID': str(os.getuid()), 'LOCAL_GID': str(os.getgid()),
}
env = root / '.env'
existing = env.read_text() if env.exists() else '# Local development only; do not commit.\n'
# Also handle a teammate who copied .env.example, retaining intentional optional blanks.
lines = existing.splitlines(keepends=True)
remaining = values.copy()
for index, line in enumerate(lines):
    if line.startswith('#') or '=' not in line:
        continue
    name, current = line.rstrip('\r\n').split('=', 1)
    if name in remaining:
        generated = remaining.pop(name)
        if not current and generated:
            lines[index] = f'{name}={generated}\n'
updated = ''.join(lines)
if updated and not updated.endswith('\n'):
    updated += '\n'
updated += ''.join(f'{key}={value}\n' for key, value in remaining.items())
if updated != existing or not env.exists():
    import tempfile
    with tempfile.NamedTemporaryFile(mode='w', dir=root, delete=False) as output:
        output.write(updated)
    os.replace(output.name, env)
os.chmod(env, 0o600)
print('Local credentials ready; existing values preserved and secrets not printed.')

key_root = root / '.secrets/jwt'
public = key_root / 'public'
public.mkdir(parents=True, exist_ok=True)
private = key_root / 'k1-private.pem'
public_key = public / 'k1.pem'
if not private.exists():
    if public_key.exists():
        raise SystemExit('Public key exists without private key; refusing to replace the signing identity.')
    descriptor = os.open(private, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(descriptor, 'wb') as output:
        subprocess.run(['openssl', 'genpkey', '-algorithm', 'RSA', '-pkeyopt', 'rsa_keygen_bits:3072'],
                       stdout=output, stderr=subprocess.DEVNULL, check=True)
os.chmod(private, 0o600)
expected = subprocess.check_output(['openssl', 'pkey', '-in', str(private), '-pubout'], stderr=subprocess.DEVNULL)
if public_key.exists() and public_key.read_bytes() != expected:
    raise SystemExit('Local JWT key pair does not match; refusing to replace existing keys.')
if not public_key.exists(): public_key.write_bytes(expected)
os.chmod(public, 0o755)
os.chmod(public_key, 0o644)
print('Local JWT signing keys ready under .secrets/jwt; supplied example keys are not used.')

# Boot-time definitions suppress RabbitMQ's automatic default-user creation.
# Merge the existing local account into an ignored file; never put credentials
# in the checked-in topology. RabbitMQ stores salted SHA-256 password hashes.
configured = dict(line.split('=', 1) for line in env.read_text().splitlines()
                  if '=' in line and not line.startswith('#'))
definitions = json.loads((root / 'infra/rabbitmq/review-definitions.json').read_text())
salt = secrets.token_bytes(4)
password_hash = base64.b64encode(salt + hashlib.sha256(
    salt + configured['RABBITMQ_PASSWORD'].encode()).digest()).decode()
username = configured['RABBITMQ_USER']
definitions['users'] = [{'name': username, 'password_hash': password_hash,
                         'hashing_algorithm': 'rabbit_password_hashing_sha256', 'tags': ['administrator']}]
definitions['permissions'] = [{'user': username, 'vhost': 'fraud',
                              'configure': '.*', 'write': '.*', 'read': '.*'}]
definitions['topic_permissions'] = []
routes = [
    ('auth', None, r'^user\.(created|status_changed|locked)$'),
    ('risk', None, r'^(transaction\.(evaluated|blocked|review)|review\.completed|rules\.changed)$'),
    ('customer', 'customer-profile.q', r'^customer\.(created|updated)$'),
    ('transaction', 'transaction-review.q', None),
    ('audit', 'audit.q', None),
    ('notification', 'notification.q', None),
]
for service, queue, routing in routes:
    user = 'svc-' + service
    password = configured[service.upper() + '_RABBIT_PASSWORD']
    salt = secrets.token_bytes(4)
    hashed = base64.b64encode(salt + hashlib.sha256(salt + password.encode()).digest()).decode()
    definitions['users'].append({'name': user, 'password_hash': hashed,
                                 'hashing_algorithm': 'rabbit_password_hashing_sha256', 'tags': []})
    definitions['permissions'].append({'user': user, 'vhost': 'fraud', 'configure': '^$',
                                       'write': r'^fraud\.events$' if routing else '^$',
                                       'read': '^' + queue.replace('.', r'\.') + '$' if queue else '^$'})
    if routing:
        definitions['topic_permissions'].append({'user': user, 'vhost':'fraud', 'exchange':'fraud.events',
                                                 'write':routing, 'read':'^$'})
broker_secrets = root / '.secrets/rabbitmq'
broker_secrets.mkdir(parents=True, exist_ok=True)
os.chmod(broker_secrets, 0o700)
broker_definitions = broker_secrets / 'definitions.json'
broker_definitions.write_text(json.dumps(definitions, indent=2) + '\n')
# The host directory is private; the mounted file must be readable by the
# container's rabbitmq UID, which differs from the host development UID.
os.chmod(broker_definitions, 0o644)
print('Local RabbitMQ definitions ready under .secrets/rabbitmq; credentials not printed.')
