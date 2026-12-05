"""CLI for held-out traffic, manual transactions and supplied known cases."""
import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import random
import sys
import threading
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from simulator.client import PlatformClient
from simulator.data import Dataset, SimulationError
from simulator.engine import Run, payload, run_known, validate_run


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command',nargs='?',choices=['run','send','known-cases'],default='run')
    parser.add_argument('--data',default=os.getenv('SIM_DATA_DIR','simulator/data'))
    parser.add_argument('--gateway',default=os.getenv('SIM_GATEWAY_URL','http://localhost:8080'))
    parser.add_argument('--scenario',choices=['normal','spike','load','demo','custom'],default='custom')
    parser.add_argument('--rate',type=float,default=5)
    parser.add_argument('--duration',type=float,default=60)
    parser.add_argument('--fraud-ratio',type=float,default=.02)
    parser.add_argument('--duplicate-ratio',type=float,default=.02)
    parser.add_argument('--seed',type=int,default=1)
    parser.add_argument('--customer-count',type=int,default=1000)
    parser.add_argument('--customer',default='C-0001')
    parser.add_argument('--amount',type=float)
    parser.add_argument('--currency',default='EUR')
    parser.add_argument('--profile',choices=['legit','fraud'],default='legit')
    parser.add_argument('--sample-id')
    parser.add_argument('--features-file',help='CUSTOM numeric JSON matching the supplied schema')
    parser.add_argument('--known-case')
    parser.add_argument('--rules-version',type=int,help='Operator-confirmed active rules version; otherwise model cases are UNVERIFIED')
    parser.add_argument('--dry-run',action='store_true')
    parser.add_argument('--metrics-port',type=int)
    parser.add_argument('--report',default='simulator/report.json')
    args=parser.parse_args()
    dataset=Dataset(args.data)
    dataset.require()
    client=PlatformClient(args.gateway,os.getenv('SIM_USER',''),os.getenv('SIM_PASSWORD',''))
    if args.dry_run:
        for _ in range(3):
            row=dataset.choose(random.Random(args.seed))
            print(json.dumps(payload(args.customer,row['amount'],args.currency,row['features'],'sim')))
        return
    if args.command=='known-cases' or args.known_case:
        ids=[args.known_case] if args.known_case else [case['id'] for case in dataset.cases]
        if not ids: raise SimulationError('No known cases supplied.',503,'KNOWN_CASES_UNAVAILABLE')
        results=[run_known(dataset,client,case,args.rules_version) for case in ids]
        print(json.dumps(results,indent=2))
        raise SystemExit(1 if any(r['comparison']=='FAIL' for r in results) else 2 if any(r['comparison']=='UNVERIFIED' for r in results) else 0)
    if args.command=='send':
        request={'source':'CUSTOM' if args.features_file else 'SAMPLE','sampleId':args.sample_id,
                 'profile':args.profile.upper(),'amount':args.amount}
        if args.features_file: request['features']=json.loads(Path(args.features_file).read_text())
        features,value,truth,adjusted=dataset.manual(request)
        print(json.dumps(client.evaluate(payload(args.customer,value,args.currency,features),truth,adjusted),indent=2))
        return
    config=dict(scenario=args.scenario,rate=args.rate,duration=args.duration,fraudRatio=args.fraud_ratio,
                duplicateRatio=args.duplicate_ratio,seed=args.seed,customerCount=args.customer_count,currency=args.currency)
    validate_run(config,dataset,float(os.getenv('SIM_MAX_RATE','20')),float(os.getenv('SIM_MAX_DURATION','300')),os.getenv('SIM_ALLOW_LOAD')=='true')
    run=Run(dataset,client,config)
    server=None
    if args.metrics_port:
        from simulator.metrics import render
        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                if self.path!='/metrics': self.send_error(404); return
                data=render([run.stats],{},run.status=='RUNNING').encode()
                self.send_response(200); self.send_header('Content-Type','text/plain; version=0.0.4'); self.end_headers(); self.wfile.write(data)
            def log_message(self,*args): pass
        server=ThreadingHTTPServer(('127.0.0.1',args.metrics_port),Handler)
        threading.Thread(target=server.serve_forever,daemon=True).start()
    worker=threading.Thread(target=run.execute)
    worker.start()
    previous=None
    try:
        while worker.is_alive():
            if previous!=run.phase:
                print(run.phase,flush=True); previous=run.phase
            worker.join(.25)
    except KeyboardInterrupt:
        run.stop.set(); worker.join()
    finally:
        if server: server.shutdown(); server.server_close()
        destination=Path(args.report); destination.parent.mkdir(parents=True,exist_ok=True)
        destination.write_text(json.dumps(run.snapshot(),indent=2)+'\n')
    print(f'{run.status}: {run.stats.requests} requests; report written.')
    if run.status=='FAILED': raise SystemExit(1)


if __name__=='__main__':
    try: main()
    except SimulationError as exc: raise SystemExit(f'{exc.code}: {exc}') from None
