"""Start or stop the isolated backend handoff with synthetic fixtures."""
import argparse
import os
from pathlib import Path
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from simulator.client import PlatformClient
from simulator.data import SimulationError
from scripts.load_console_image import load_console

PROJECT = 'antifraud-team-demo'
COMMAND = ['docker', 'compose', '-p', PROJECT, '-f', 'compose.yaml', '-f', 'compose.console.yaml',
           '-f', 'compose.team-demo.yaml', '--profile', 'apps', '--profile', 'console']


def seed(gateway, password):
    client = PlatformClient(gateway, 'admin@bank.internal', password)
    def wait_for(path):
        deadline = time.monotonic() + 180
        while True:
            try:
                status, data, _, _ = client.request('GET', path)
            except (OSError, SimulationError):
                status = 0
            if status == 200:
                return data
            if time.monotonic() >= deadline:
                raise SystemExit(f'Demo endpoint {path} did not become ready. Inspect the demo project logs.')
            time.sleep(3)

    rules = wait_for('/api/v1/decision-rules')
    for path in ('/api/v1/customers?size=1', '/api/v1/transactions?size=1', '/api/v1/audit?size=1',
                 '/api/v1/notifications/unread-count'):
        wait_for(path)
    capability = wait_for('/api/v1/simulator/capabilities')
    if not capability.get('datasetReady') or capability.get('sampleCount') != 3:
        raise SystemExit('The three synthetic demo samples could not be loaded.')
    if rules.get('active') is None:
        status, _, _, _ = client.request('PUT', '/api/v1/decision-rules', {'probabilityThreshold':0.8,'uncertaintyThreshold':0.25})
        if status != 200:
            raise SystemExit(f'Demo rule creation returned HTTP {status}.')
    subprocess.run([sys.executable, 'simulator/seed_customers.py', '--gateway', gateway, '--count', '3'],
                   cwd=ROOT, check=True, env={**os.environ,'SEED_USER':'admin@bank.internal','SEED_PASSWORD':password})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', nargs='?', choices=['start', 'stop'], default='start')
    action = parser.parse_args().action
    subprocess.run([sys.executable,'scripts/init_local_env.py'], cwd=ROOT, check=True)
    env = {**os.environ, 'AUDIT_IMAGE': PROJECT + '-audit-service'}
    if action == 'stop':
        subprocess.run(COMMAND + ['down'], cwd=ROOT, env=env, check=True)
        return
    load_console()
    subprocess.run(COMMAND + ['build'], cwd=ROOT, env=env, check=True)
    subprocess.run(COMMAND + ['up','-d','--no-build','--wait','--wait-timeout','300'], cwd=ROOT, env=env, check=True)
    config = dict(line.split('=',1) for line in (ROOT/'.env').read_text().splitlines() if '=' in line and not line.startswith('#'))
    seed('http://127.0.0.1:18080', config['BOOTSTRAP_ADMIN_PASSWORD'])
    print('Demo console http://localhost:15173 | Gateway http://localhost:18080 | RabbitMQ http://localhost:15673')
    print('Sign in as admin@bank.internal with BOOTSTRAP_ADMIN_PASSWORD from your local .env.')


if __name__ == '__main__':
    main()
