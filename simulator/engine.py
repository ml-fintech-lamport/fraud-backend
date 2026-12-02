"""Bounded open-loop runner shared by CLI and control API."""
from collections import Counter, deque
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import json
import math
from pathlib import Path
import random
import re
import threading
import time
import uuid
from .data import SimulationError, numeric


def now():
    return datetime.now(timezone.utc).isoformat()


def payload(customer, value, currency, features, prefix='man'):
    if not isinstance(customer, str) or not re.fullmatch(r'C-[0-9]{1,10}', customer):
        raise SimulationError('Customer ID must use C- followed by 1 to 10 digits.')
    if not isinstance(currency, str) or not re.fullmatch('[A-Z]{3}', currency):
        raise SimulationError('Currency must be three uppercase letters.')
    identifier = prefix + uuid.uuid4().hex[:8] + '-0000001'
    return {'transactionId':identifier, 'customerId':customer, 'amount':value, 'currency':currency,
            'timestamp':now(), 'features':features}


def equivalent(a, b):
    fields = ('transactionId', 'decision', 'reason', 'fraudProbability', 'uncertainty', 'modelVersion')
    return a['httpStatus'] == b['httpStatus'] == 200 and all(a.get(k) == b.get(k) for k in fields)


class Statistics:
    def __init__(self):
        self.lock = threading.RLock()
        self.statuses, self.verdicts, self.decisions, self.pods = Counter(), Counter(), Counter(), Counter()
        self.labels = Counter()
        self.latencies, self.recent = deque(maxlen=10000), deque(maxlen=20)
        self.requests = self.late = self.dropped = self.duplicates = self.matches = self.fallbacks = 0
        self.buckets = Counter()
        self.latency_sum = 0.0

    def record(self, result, duplicate=False):
        with self.lock:
            self.requests += 1
            self.statuses[str(result['httpStatus'])] += 1
            seconds = result['latencyMs'] / 1000
            self.latency_sum += seconds
            for bucket in (.05, .1, .25, .5, 1, 2.5, 5, 10, float('inf')):
                if seconds <= bucket: self.buckets[bucket] += 1
            self.latencies.append(result['latencyMs'])
            self.pods[result.get('servedBy') or 'unreported'] += 1
            if not duplicate:
                self.verdicts[result['verdict']] += 1
                if result['httpStatus'] == 200:
                    self.decisions[result['decision']] += 1
                    self.labels[(result['decision'],result.get('reason','UNKNOWN'),result['groundTruth'])] += 1
                    self.fallbacks += result.get('reason') == 'FALLBACK'
                self.recent.append(result)

    def snapshot(self):
        with self.lock:
            ordered = sorted(self.latencies)
            quantile = lambda q: round(ordered[max(0, math.ceil(len(ordered)*q)-1)], 2) if ordered else 0
            decisions = sum(self.decisions.values())
            return dict(requests=self.requests, httpStatuses=dict(self.statuses), decisions=dict(self.decisions),
                        verdicts=dict(self.verdicts), repartition_par_pod=dict(self.pods), envois_en_retard=self.late,
                        dropped=self.dropped, duplicateRequests=self.duplicates, identicalReplays=self.matches,
                        reviewRate=self.decisions['REVIEW']/decisions if decisions else 0,
                        fallbackRate=self.fallbacks/decisions if decisions else 0,
                        latencyMs={'p50':quantile(.5), 'p95':quantile(.95), 'p99':quantile(.99)},
                        latencyWindow=10000, recent=list(self.recent))


def stages(config):
    scenario = config.get('scenario', 'custom')
    if scenario == 'normal': return [(60, 5, .02, 'normal')]
    if scenario == 'spike': return [(30, 5, .02, 'normal'), (20, 5, .3, 'fraud spike'), (30, 5, .02, 'recovery')]
    if scenario == 'load': return [(20, rate, .02, 'load') for rate in (10, 50, 150)]
    if scenario == 'demo': return [(30, 5, .02, 'normal'), (20, 5, .3, 'fraud spike'),
                                  (30, 5, .02, 'Stop ML externally now'), (30, 5, .02, 'Restart ML externally now')]
    if scenario != 'custom': raise SimulationError('Unknown scenario.')
    return [(config.get('duration', 60), config.get('rate', 5), config.get('fraudRatio', .02), 'custom')]


class Run:
    def __init__(self, dataset, client, config, workers=8, aggregate=None):
        self.dataset, self.client, self.config, self.workers = dataset, client, config, workers
        self.id, self.stats, self.stop = 'sim'+uuid.uuid4().hex[:8], Statistics(), threading.Event()
        self.status, self.phase, self.started, self.finished = 'RUNNING', 'starting', now(), None
        self.failure = None
        self.aggregate = aggregate

    def snapshot(self):
        return dict(runId=self.id, status=self.status, phase=self.phase, startedAt=self.started,
                    finishedAt=self.finished, config=self.config, failure=self.failure, dataset=self.dataset.metadata, **self.stats.snapshot())

    def execute(self):
        rng, number = random.Random(self.config.get('seed', 1)), 0
        capacity = threading.BoundedSemaphore(self.workers * 2)
        def submit(body, truth, replay):
            try:
                first = self.client.evaluate(body, truth)
                self.stats.record(first)
                if self.aggregate: self.aggregate.record(first)
                if replay and first['httpStatus'] == 200 and not self.stop.is_set():
                    second = self.client.evaluate(body, truth)
                    self.stats.record(second, duplicate=True)
                    if self.aggregate: self.aggregate.record(second, duplicate=True)
                    with self.stats.lock:
                        self.stats.duplicates += 1
                        self.stats.matches += equivalent(first, second)
            except Exception:
                self.failure = 'A submission failed unexpectedly; scheduling stopped.'
                self.stop.set()
            finally:
                capacity.release()
        try:
            self.dataset.require()
            self.client.authenticate()
            with ThreadPoolExecutor(max_workers=self.workers) as pool:
                for duration, rate, ratio, phase in stages(self.config):
                    if self.stop.is_set(): break
                    self.phase = phase
                    start = time.monotonic()
                    for i in range(math.ceil(duration * rate)):
                        due = start + i / rate
                        if self.stop.wait(max(0, due - time.monotonic())): break
                        late = time.monotonic() - due > 1 / rate
                        acquired = capacity.acquire(blocking=False)
                        with self.stats.lock:
                            self.stats.late += bool(late or not acquired)
                            self.stats.dropped += not acquired
                        if not acquired: continue
                        row = self.dataset.choose(rng, 'FRAUD' if rng.random() < ratio else 'LEGIT')
                        number += 1
                        body = payload(f'C-{rng.randint(1,self.config.get("customerCount",1000)):04d}', row['amount'],
                                       self.config.get('currency','EUR'), dict(row['features']))
                        body['transactionId'] = f'{self.id}-{number:07d}'
                        pool.submit(submit, body, 'FRAUD' if row['label'] else 'LEGIT', rng.random() < self.config.get('duplicateRatio',.02))
                self.phase = 'draining in-flight requests'
            self.status = 'FAILED' if self.failure else 'STOPPED' if self.stop.is_set() else 'COMPLETED'
        except Exception:
            self.status, self.failure = 'FAILED', 'Run could not continue. Check dataset availability and SYSTEM authentication.'
        finally:
            self.phase, self.finished = 'finished', now()


def validate_run(config, dataset, max_rate=20, max_duration=300, allow_load=False):
    dataset.require()
    if config.get('scenario') == 'load' and not allow_load:
        raise SimulationError('Load scenarios are disabled on this server.', 403, 'LOAD_DISABLED')
    plan = stages(config)
    if not numeric(max_rate) or not numeric(max_duration) or not 0 < max_rate <= 150 or not 0 < max_duration <= 3600:
        raise SimulationError('Invalid configured rate or duration ceiling.')
    if any(not numeric(rate) or rate <= 0 or rate > max_rate or not 0 <= ratio <= 1 for _,rate,ratio,_ in plan) or not 0 < sum(s[0] for s in plan) <= max_duration:
        raise SimulationError('Scenario exceeds the configured rate or duration ceiling.')
    if not 0 <= config.get('duplicateRatio', .02) <= 1 or not 1 <= config.get('customerCount',1000) <= 1000:
        raise SimulationError('Invalid duplicate ratio or customer pool size.')
    for _,_,ratio,_ in plan:
        if (ratio > 0 and not dataset.groups[1]) or (ratio < 1 and not dataset.groups[0]):
            raise SimulationError('Requested fraud ratio requires both dataset classes.', 422)


def run_known(dataset, client, case_id, current_rules=None):
    dataset.require()
    case = next((c for c in dataset.cases if c['id'] == case_id), None)
    if case is None: raise SimulationError('Known case not found.', 404, 'NOT_FOUND')
    row = dataset.by_id[str(case['sampleId'])]
    body = payload(case.get('customerId','C-0001'), row['amount'], case.get('currency','EUR'), dict(row['features']))
    kind = case.get('kind','sample')
    if kind == 'invalid-currency': body['currency'] = 'eur'
    if kind == 'invalid-features': body['features'][dataset.features[0]] = 'invalid'
    if kind == 'unknown-customer': body['customerId'] = 'C-9999'
    first = client.evaluate(body, 'FRAUD' if row['label'] else 'LEGIT')
    result = first
    if kind in ('replay','conflict'):
        second = dict(body)
        if kind == 'conflict': second['amount'] += .01
        result = client.evaluate(second, first['groundTruth'])
    matched = all(result.get(k) == v for k,v in case['expected'].items())
    if kind == 'replay': matched = matched and equivalent(first,result)
    compatible = (dataset.model_version is None or result.get('modelVersion') == dataset.model_version) and (
        dataset.rules_version is None or current_rules == dataset.rules_version)
    # Model-dependent cases cannot certify expectations without their model/rules versions.
    if kind == 'sample' and (dataset.model_version is None or dataset.rules_version is None): compatible = False
    return {'caseId':case_id, 'expected':case['expected'], 'result':result,
            'comparison':'PASS' if matched and compatible else 'FAIL' if compatible else 'UNVERIFIED',
            'modelVersion':dataset.model_version, 'rulesVersion':dataset.rules_version}
