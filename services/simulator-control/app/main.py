"""ADMIN-only control plane. SYSTEM credentials never leave this process."""
from collections import Counter
from contextlib import asynccontextmanager
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import threading
import uuid

from fastapi import Depends, FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse, Response
from fastapi.openapi.utils import get_openapi
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from starlette.exceptions import HTTPException
import jwt
from pydantic import BaseModel, ConfigDict, Field, model_validator
from typing import Literal
from simulator.client import PlatformClient
from simulator.data import Dataset, SimulationError, numeric
from simulator.engine import Run, Statistics, payload, run_known, validate_run
from simulator.metrics import render


class StrictBody(BaseModel):
    model_config = ConfigDict(extra='forbid', allow_inf_nan=False, strict=True)


class RunBody(StrictBody):
    scenario: Literal['normal','spike','load','demo','custom'] = 'custom'
    rate: float = Field(default=5, gt=0, le=150)
    duration: float = Field(default=60, gt=0, le=3600)
    fraudRatio: float = Field(default=.02, ge=0, le=1)
    duplicateRatio: float = Field(default=.02, ge=0, le=1)
    seed: int = Field(default=1, strict=True)
    customerCount: int = Field(default=1000, ge=1, le=1000, strict=True)
    currency: str = Field(default='EUR', pattern='^[A-Z]{3}$')


class ManualBody(StrictBody):
    customerId: str = Field(pattern=r'^C-[0-9]{1,10}$')
    amount: float | None = Field(default=None, ge=.01, lt=1e15)
    currency: str = Field(default='EUR', pattern='^[A-Z]{3}$')
    source: Literal['SAMPLE','CUSTOM'] = 'SAMPLE'
    profile: Literal['LEGIT','FRAUD'] | None = None
    sampleId: str | int | None = None
    features: dict[str, object] | None = None

    @model_validator(mode='after')
    def source_fields(self):
        if self.source=='CUSTOM':
            if self.amount is None or not self.features or len(self.features)>64 or not all(numeric(v) for v in self.features.values()):
                raise ValueError('CUSTOM requires amount and finite numeric features (maximum 64).')
            if self.profile is not None or self.sampleId is not None: raise ValueError('CUSTOM cannot select a sample.')
        elif self.features is not None or (self.profile is not None and self.sampleId is not None):
            raise ValueError('SAMPLE selects either a profile or an ID, without custom features.')
        return self


class State:
    def __init__(self):
        self.dataset = Dataset(os.getenv('SIM_DATA_DIR','simulator/data'))
        timeout = float(os.getenv('SIM_HTTP_TIMEOUT','5'))
        if not 0 < timeout <= 30:
            raise ValueError('SIM_HTTP_TIMEOUT must be between 0 and 30 seconds')
        self.client = PlatformClient(os.getenv('SIM_GATEWAY_URL','http://localhost:8080'),
                                     os.getenv('SIM_USER',''),os.getenv('SIM_PASSWORD',''),timeout=timeout)
        self.max_rate = float(os.getenv('SIM_MAX_RATE','20'))
        self.max_duration = float(os.getenv('SIM_MAX_DURATION','300'))
        self.allow_load = os.getenv('SIM_ALLOW_LOAD','false')=='true'
        self.workers = int(os.getenv('SIM_WORKERS','8'))
        if not 1 <= self.workers <= 64 or not 0 < self.max_rate <= 150 or not 0 < self.max_duration <= 3600:
            raise ValueError('Invalid simulator limits')
        self.lock, self.manual_slots = threading.RLock(), threading.BoundedSemaphore(4)
        self.runs, self.workers_by_run, self.manual = {}, {}, Counter()
        self.totals = Statistics()
        self.reports=Path(os.getenv('SIM_REPORT_DIR','simulator/reports'))
        self.reports.mkdir(parents=True,exist_ok=True)
        for report in sorted(self.reports.glob('sim*.json'),key=lambda p:p.stat().st_mtime)[-50:]:
            try:
                data=json.loads(report.read_text())
                if data['status']=='RUNNING': data['status']='INTERRUPTED'; data['phase']='service restarted'
                self.runs[data['runId']]=data
            except (OSError,ValueError,KeyError): pass
        self.keys={p.stem:p.read_bytes() for p in Path(os.getenv('JWT_PUBLIC_KEYS_DIR','.secrets/jwt/public')).glob('*.pem')}

    def save(self, data):
        path=self.reports/(data['runId']+'.json')
        temporary=path.with_suffix('.tmp')
        temporary.write_text(json.dumps(data,indent=2)+'\n')
        temporary.chmod(0o600)
        temporary.replace(path)

    def view(self, identifier):
        with self.lock:
            item=self.runs.get(identifier)
            if item is None: raise SimulationError('Run not found.',404,'NOT_FOUND')
            return item.snapshot() if isinstance(item,Run) else item.copy()

    def shutdown(self):
        with self.lock:
            for run in self.runs.values():
                if isinstance(run,Run): run.stop.set()
            workers=list(self.workers_by_run.values())
        for worker in workers: worker.join(timeout=30)


@asynccontextmanager
async def lifespan(app):
    app.state.sim=State()
    yield
    app.state.sim.shutdown()


class ErrorResponse(BaseModel):
    timestamp: datetime
    status: int
    error: str
    message: str
    path: str
    traceId: str
    details: list[str]


app=FastAPI(title='Antifraud simulator control',version='0.1.0',lifespan=lifespan,docs_url=None,redoc_url=None,openapi_url=None)
security=HTTPBearer(auto_error=False)


def state(request: Request): return request.app.state.sim


def error(request, status, code, message, details=None):
    return JSONResponse(status_code=status,content={'timestamp':datetime.now(timezone.utc).isoformat(),
        'status':status,'error':code,'message':message,'path':request.url.path,
        'traceId':getattr(request.state,'trace',''),'details':details or []})


@app.middleware('http')
async def trace_and_size(request, call_next):
    incoming=request.headers.get('x-trace-id','')
    request.state.trace=incoming if re.fullmatch(r'[A-Za-z0-9_-]{1,64}',incoming) else uuid.uuid4().hex
    if request.method in ('POST','PUT'):
        chunks=[]; size=0
        async for chunk in request.stream():
            size+=len(chunk)
            if size>65536:
                response=error(request,413,'PAYLOAD_TOO_LARGE','Request body exceeds 64 KiB.')
                response.headers['X-Trace-Id']=request.state.trace
                return response
            chunks.append(chunk)
        request._body=b''.join(chunks)
    response=await call_next(request)
    response.headers['X-Trace-Id']=request.state.trace
    response.headers['Cache-Control']='no-store'
    return response


@app.exception_handler(SimulationError)
async def domain_error(request, exc): return error(request,exc.status,exc.code,str(exc))


@app.exception_handler(RequestValidationError)
async def validation_error(request, exc):
    return error(request,400,'VALIDATION_ERROR','Invalid request.',
                 ['.'.join(str(p) for p in e['loc']) + ': Invalid value' for e in exc.errors()])


@app.exception_handler(Exception)
async def internal_error(request, exc): return error(request,500,'INTERNAL_ERROR','Request could not be completed.')


@app.exception_handler(HTTPException)
async def http_error(request, exc):
    return error(request,exc.status_code,'NOT_FOUND' if exc.status_code==404 else 'HTTP_ERROR','Endpoint unavailable.')


def admin(request: Request, credential: HTTPAuthorizationCredentials | None = Depends(security)):
    if credential is None: raise SimulationError('Authentication required.',401,'UNAUTHORIZED')
    try:
        header=jwt.get_unverified_header(credential.credentials)
        kid=header.get('kid')
        if not isinstance(kid,str) or not re.fullmatch(r'[A-Za-z0-9_-]{1,64}',kid): raise jwt.InvalidTokenError()
        key=state(request).keys.get(kid)
        if key is None: raise jwt.InvalidTokenError()
        claims=jwt.decode(credential.credentials,key,algorithms=['RS256'],issuer='fraud-auth',audience='fraud-platform',
                          options={'require':['exp','iss','aud','sub','role']})
        if not isinstance(claims['sub'],str) or not claims['sub']: raise jwt.InvalidTokenError()
    except jwt.PyJWTError:
        raise SimulationError('Authentication required.',401,'UNAUTHORIZED') from None
    if claims['role']!='ADMIN': raise SimulationError('Access denied.',403,'FORBIDDEN')
    return claims['sub']


@app.get('/health')
def health(): return {'status':'UP'}


@app.get('/metrics')
def metrics(request: Request):
    s=state(request)
    with s.lock:
        runs=[r for r in s.runs.values() if isinstance(r,Run)]
        data=render([s.totals],dict(s.manual),any(r.status=='RUNNING' for r in runs))
    return Response(data,media_type='text/plain; version=0.0.4')


PREFIX='/api/v1/simulator'


@app.get(PREFIX+'/capabilities',dependencies=[Depends(admin)])
def capabilities(request: Request):
    s=state(request)
    return {'datasetReady':s.dataset.unavailable is None,'datasetMessage':s.dataset.unavailable,
            'systemConfigured':bool(s.client.username and s.client.password),'sampleCount':len(s.dataset.rows),
            'maxRate':s.max_rate,'maxDuration':s.max_duration,'allowLoad':s.allow_load,
            'knownCasesCount':len(s.dataset.cases),'auditIntegrated':False}


@app.get(PREFIX+'/runs',dependencies=[Depends(admin)])
def runs(request: Request):
    s=state(request)
    with s.lock: ids=list(s.runs)[::-1]
    return {'content':[s.view(i) for i in ids]}


@app.post(PREFIX+'/runs',status_code=202)
def start_run(body: RunBody, request: Request, actor=Depends(admin)):
    s=state(request); config=body.model_dump()
    validate_run(config,s.dataset,s.max_rate,s.max_duration,s.allow_load)
    if not s.client.username or not s.client.password: raise SimulationError('SYSTEM credentials are not configured.',503,'SIMULATOR_UNAVAILABLE')
    with s.lock:
        if any(isinstance(r,Run) and r.status=='RUNNING' for r in s.runs.values()):
            raise SimulationError('An execution is already active.',409,'CONFLICT')
        while len(s.runs)>=50:
            old=next(iter(s.runs)); del s.runs[old]
        run=Run(s.dataset,s.client,config,s.workers,s.totals)
        initial=run.snapshot(); initial['triggeredBy']=actor; s.save(initial)
        s.runs[run.id]=run
        def work():
            try:
                run.execute()
                result=run.snapshot(); result['triggeredBy']=actor; s.save(result)
            finally:
                with s.lock: s.workers_by_run.pop(run.id,None)
        worker=threading.Thread(target=work,name=run.id,daemon=True)
        s.workers_by_run[run.id]=worker; worker.start()
        return run.snapshot()


@app.get(PREFIX+'/runs/{run_id}',dependencies=[Depends(admin)])
def get_run(run_id: str, request: Request): return state(request).view(run_id)


@app.post(PREFIX+'/runs/{run_id}/stop')
def stop_run(run_id: str, request: Request, actor=Depends(admin)):
    s=state(request)
    with s.lock:
        s.view(run_id)
        run=s.runs[run_id]
        if isinstance(run,Run): run.stop.set()
    return s.view(run_id)


@app.get(PREFIX+'/runs/{run_id}/report',dependencies=[Depends(admin)])
def report(run_id: str, request: Request):
    data=state(request).view(run_id)
    if data['status']=='RUNNING': raise SimulationError('Report is available after the run finishes.',409,'IN_PROGRESS')
    return data


def record_manual(s, result):
    with s.lock:
        s.manual[(result.get('decision','ERROR'),result.get('reason','ERROR'),str(result['httpStatus']))]+=1


@app.post(PREFIX+'/transactions')
def manual(body: ManualBody, request: Request, actor=Depends(admin)):
    s=state(request)
    if not s.manual_slots.acquire(blocking=False): raise SimulationError('Manual submission capacity reached.',429,'RATE_LIMITED')
    try:
        features,value,truth,adjusted=s.dataset.manual(body.model_dump(exclude_none=True))
        result=s.client.evaluate(payload(body.customerId,value,body.currency,features),truth,adjusted)
        record_manual(s,result)
        return result
    finally: s.manual_slots.release()


@app.get(PREFIX+'/samples',dependencies=[Depends(admin)])
def samples(request: Request, page: int=0, size: int=20):
    s=state(request); s.dataset.require()
    if page<0 or not 1<=size<=100: raise SimulationError('Invalid pagination.')
    rows=s.dataset.rows[page*size:(page+1)*size]
    return {'content':[{'sampleId':r['id'],'amount':r['amount'],'groundTruth':'FRAUD' if r['label'] else 'LEGIT'} for r in rows],
            'page':page,'size':size,'totalElements':len(s.dataset.rows),'totalPages':(len(s.dataset.rows)+size-1)//size}


@app.get(PREFIX+'/known-cases',dependencies=[Depends(admin)])
def known(request: Request):
    data=state(request).dataset
    return {'modelVersion':data.model_version,'rulesVersion':data.rules_version,
            'content':[{k:c[k] for k in ('id','title','expected') if k in c} for c in data.cases]}


@app.post(PREFIX+'/known-cases/{case_id}/run')
def known_run(case_id: str, request: Request, actor=Depends(admin)):
    s=state(request)
    if not s.manual_slots.acquire(blocking=False): raise SimulationError('Manual submission capacity reached.',429,'RATE_LIMITED')
    try:
        # Use the caller's ADMIN token only for the read-only rule-version lookup.
        token=request.headers['authorization'].split(' ',1)[1]
        status,rule,_,_=s.client._request('GET','/api/v1/decision-rules?size=1',token=token)
        current=rule.get('active',{}).get('version') if status==200 and rule.get('active') else None
        result=run_known(s.dataset,s.client,case_id,current)
        if s.dataset.rules_version is not None:
            status,after,_,_=s.client._request('GET','/api/v1/decision-rules?size=1',token=token)
            if status!=200 or not after.get('active') or after['active'].get('version')!=current:
                result['comparison']='UNVERIFIED'
        record_manual(s,result['result'])
        return result
    finally: s.manual_slots.release()


def control_openapi():
    if app.openapi_schema is None:
        schema = get_openapi(title=app.title, version=app.version, routes=app.routes)
        schema.setdefault('components', {}).setdefault('schemas', {})['ErrorResponse'] = ErrorResponse.model_json_schema()
        for path, operations in schema['paths'].items():
            if path.startswith(PREFIX):
                for operation in operations.values():
                    responses = operation['responses']
                    responses.pop('422', None)
                    for status in (400, 401, 403, 404, 409, 413, 429, 503):
                        responses[str(status)] = {'description': 'Request rejected or service unavailable', 'content': {
                            'application/json': {'schema': {'$ref':'#/components/schemas/ErrorResponse'}}}}
        app.openapi_schema = schema
    return app.openapi_schema


app.openapi = control_openapi
