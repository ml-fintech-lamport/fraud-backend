"""Focused synthetic contract fixtures; not real dataset/model validation."""
import importlib.util
import json
import os
from pathlib import Path
import tempfile
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from unittest.mock import patch
import jwt
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.hazmat.primitives import serialization
from fastapi.testclient import TestClient
from simulator.data import Dataset
from simulator.engine import Run, validate_run

ROOT=Path(__file__).resolve().parents[3]
spec=importlib.util.spec_from_file_location('simulator_control',ROOT/'services/simulator-control/app/main.py')
module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)


class ControlTest(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.root=Path(self.temp.name)
        (self.root/'feature_schema.json').write_text(json.dumps({'features':['probability','Amount']}))
        rows=[{'id':1,'amount':10,'features':{'probability':.1,'Amount':10},'label':0},
              {'id':2,'amount':20,'features':{'probability':.9,'Amount':20},'label':1}]
        (self.root/'sample_transactions.jsonl').write_text(''.join(json.dumps(r)+'\n' for r in rows))
        self.calls=[]
        calls=self.calls
        class Handler(BaseHTTPRequestHandler):
            def do_POST(handler):
                data=json.loads(handler.rfile.read(int(handler.headers['Content-Length'])))
                if handler.path.endswith('/login'):
                    response={'accessToken':'server-system-token','expiresIn':60}
                else:
                    calls.append((data,dict(handler.headers)))
                    time.sleep(.025)
                    response={'transactionId':data['transactionId'],'decision':'APPROVE','reason':'LOW_RISK',
                              'fraudProbability':.1,'uncertainty':.1,'modelVersion':'test-only'}
                raw=json.dumps(response).encode()
                handler.send_response(200);handler.send_header('Content-Type','application/json');handler.send_header('Content-Length',str(len(raw)))
                handler.send_header('X-Trace-Id',handler.headers.get('X-Trace-Id','test'));handler.send_header('X-Served-By','test-instance');handler.end_headers();handler.wfile.write(raw)
            def log_message(self,*args): pass
        self.server=ThreadingHTTPServer(('127.0.0.1',0),Handler)
        threading.Thread(target=self.server.serve_forever,daemon=True).start()
        self.key=rsa.generate_private_key(public_exponent=65537,key_size=2048)
        (self.root/'k1.pem').write_bytes(self.key.public_key().public_bytes(serialization.Encoding.PEM,serialization.PublicFormat.SubjectPublicKeyInfo))
        self.env=patch.dict(os.environ,{'SIM_DATA_DIR':str(self.root),'SIM_REPORT_DIR':str(self.root/'reports'),
            'JWT_PUBLIC_KEYS_DIR':str(self.root),'SIM_USER':'system','SIM_PASSWORD':'test-only',
            'SIM_GATEWAY_URL':f'http://127.0.0.1:{self.server.server_port}','SIM_MAX_RATE':'20','SIM_MAX_DURATION':'120','SIM_ALLOW_LOAD':'false'})
        self.env.start();self.client=TestClient(module.app);self.client.__enter__()

    def tearDown(self):
        self.client.__exit__(None,None,None);self.env.stop();self.server.shutdown();self.server.server_close();self.temp.cleanup()

    def headers(self,role='ADMIN',**changes):
        claims={'iss':'fraud-auth','aud':'fraud-platform','sub':'123','role':role,'exp':int(time.time())+60}
        claims.update(changes)
        token=jwt.encode(claims,self.key,algorithm='RS256',headers={'kid':'k1'})
        return {'Authorization':'Bearer '+token,'X-Trace-Id':'control-test'}

    def test_roles_validation_and_manual_label_secrecy(self):
        path='/api/v1/simulator/transactions';body={'customerId':'C-0001','sampleId':1}
        for role in ('ANALYST','SYSTEM'):
            self.assertEqual(403,self.client.post(path,json=body,headers=self.headers(role)).status_code)
        self.assertEqual(401,self.client.post(path,json=body,headers=self.headers(exp=1)).status_code)
        self.assertEqual(401,self.client.post(path,json=body).status_code)
        self.assertEqual(400,self.client.post(path,json={**body,'label':1},headers=self.headers()).status_code)
        response=self.client.post(path,json=body,headers=self.headers())
        self.assertEqual(200,response.status_code);result=response.json()
        self.assertEqual('LEGIT',result['groundTruth']);self.assertEqual('test-instance',result['servedBy'])
        self.assertNotIn('features',result);self.assertNotIn('server-system-token',response.text)
        sent,headers=self.calls[0]
        self.assertNotIn('label',sent);self.assertNotIn('groundTruth',sent)
        self.assertEqual(sent['transactionId'],headers['Idempotency-Key'])
        self.assertEqual('Bearer server-system-token',headers['Authorization'])
        adjusted=self.client.post(path,json={**body,'amount':12},headers=self.headers()).json()
        self.assertTrue(adjusted['featuresAdjusted']);self.assertEqual('UNKNOWN',adjusted['groundTruth'])
        metrics=self.client.get('/metrics').text
        self.assertIn('sim_manual_total',metrics);self.assertNotIn('sim_decisions_total{',metrics)

    def test_run_limits_single_run_stop_and_report(self):
        path='/api/v1/simulator/runs';headers=self.headers()
        self.assertEqual(403,self.client.post(path,json={'scenario':'load'},headers=headers).status_code)
        self.assertEqual(400,self.client.post(path,json={'rate':21},headers=headers).status_code)
        run=self.client.post(path,json={'rate':10,'duration':30,'customerCount':1,'fraudRatio':0,'duplicateRatio':1},headers=headers)
        self.assertEqual(202,run.status_code);run_id=run.json()['runId']
        self.assertEqual(409,self.client.post(path,json={},headers=headers).status_code)
        self.assertEqual(409,self.client.get(path+'/'+run_id+'/report',headers=headers).status_code)
        time.sleep(.3)
        self.client.post(path+'/'+run_id+'/stop',headers=headers)
        deadline=time.monotonic()+3
        while time.monotonic()<deadline:
            snapshot=self.client.get(path+'/'+run_id,headers=headers).json()
            if snapshot['status']!='RUNNING': break
            time.sleep(.02)
        self.assertEqual('STOPPED',snapshot['status']);self.assertGreater(snapshot['duplicateRequests'],0)
        self.assertEqual(snapshot['duplicateRequests'],snapshot['identicalReplays'])
        self.assertEqual(snapshot['requests']-snapshot['duplicateRequests'],snapshot['verdicts']['LEGIT_APPROVED'])
        self.assertEqual(200,self.client.get(path+'/'+run_id+'/report',headers=headers).status_code)
        self.assertTrue((self.root/'reports'/f'{run_id}.json').exists())
        self.assertIn('truth="LEGIT"',self.client.get('/metrics').text)

    def test_missing_dataset_and_invalid_custom_fail_explicitly(self):
        state=self.client.app.state.sim
        state.dataset=Dataset(self.root/'absent')
        cap=self.client.get('/api/v1/simulator/capabilities',headers=self.headers()).json()
        self.assertFalse(cap['datasetReady'])
        response=self.client.post('/api/v1/simulator/transactions',json={'customerId':'C-0001','sampleId':1},headers=self.headers())
        self.assertEqual(503,response.status_code);self.assertEqual('DATASET_UNAVAILABLE',response.json()['error'])
        response=self.client.post('/api/v1/simulator/transactions',json={'customerId':'C-0001','source':'CUSTOM','amount':1,'features':{'a':True}},headers=self.headers())
        self.assertEqual(400,response.status_code);self.assertNotIn('input',response.text)


if __name__=='__main__': unittest.main()
