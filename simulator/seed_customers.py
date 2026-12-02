"""Create only missing local simulation customers through the ADMIN API."""
import argparse
import os
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from simulator.client import PlatformClient


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--gateway',default=os.getenv('SIM_GATEWAY_URL','http://localhost:8080'))
    parser.add_argument('--count',type=int,default=1000)
    args=parser.parse_args()
    if not 1 <= args.count <= 1000: parser.error('Count must be 1..1000.')
    client=PlatformClient(args.gateway,os.getenv('SEED_USER',''),os.getenv('SEED_PASSWORD',''))
    created=existing=0
    for index in range(1,args.count+1):
        customer=f'C-{index:04d}'
        status,_,_,_=client.request('GET','/api/v1/customers/'+customer)
        if status==200:
            existing+=1
            continue
        if status!=404: raise SystemExit(f'Customer lookup failed with HTTP {status}; stopped without overwriting records.')
        status,_,_,_=client.request('POST','/api/v1/customers',{'customerId':customer,'fullName':f'Simulation customer {index}', 'country':'MA','segment':'RETAIL'})
        if status!=201: raise SystemExit(f'Customer creation failed with HTTP {status}.')
        created+=1
    print(f'Created {created}; preserved {existing} existing customers. No statuses changed.')


if __name__=='__main__': main()
