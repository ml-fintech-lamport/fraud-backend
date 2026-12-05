"""Create only missing local simulation customers through the ADMIN API."""
import argparse
import os
from pathlib import Path
import sys
import time
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from simulator.client import PlatformClient


TRANSIENT_STATUS = {0, 502, 503, 504}


def ensure_customer(client, index):
    customer = f'C-{index:04d}'
    path = '/api/v1/customers/' + customer
    payload = {'customerId': customer, 'fullName': f'Simulation customer {index}',
               'country': 'MA', 'segment': 'RETAIL'}
    for attempt in range(4):
        if attempt:
            time.sleep(2)
        status, *_ = client.request('GET', path)
        if status == 200:
            return False
        if status in TRANSIENT_STATUS:
            continue
        if status != 404:
            raise SystemExit(f'Lookup for {customer} returned HTTP {status}.')
        # A timed-out POST may already have committed. The last attempt only reads back the ID.
        if attempt == 3:
            break
        status, *_ = client.request('POST', '/api/v1/customers', payload)
        if status == 201:
            return True
        if status != 409 and status not in TRANSIENT_STATUS:
            raise SystemExit(f'Creation of {customer} returned HTTP {status}.')
    raise SystemExit(f'Could not confirm {customer}. Rerun when the customer service is ready.')


def seed_customers(client, count):
    created = sum(ensure_customer(client, index) for index in range(1, count + 1))
    print(f'Confirmed {count} customers, including {created} acknowledged creations.')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--gateway', default=os.getenv('SIM_GATEWAY_URL', 'http://localhost:8080'))
    parser.add_argument('--count', type=int, default=1000)
    args = parser.parse_args()
    if not 1 <= args.count <= 1000:
        parser.error('Count must be 1..1000.')
    client = PlatformClient(args.gateway, os.getenv('SEED_USER', ''), os.getenv('SEED_PASSWORD', ''))
    seed_customers(client, args.count)


if __name__=='__main__': main()
