"""Strict ML-team dataset boundary; no synthetic production samples."""
import json
import math
import random
import re
from decimal import Decimal, InvalidOperation
from pathlib import Path


class SimulationError(Exception):
    def __init__(self, message, status=400, code='VALIDATION_ERROR'):
        super().__init__(message)
        self.status, self.code = status, code


def numeric(value):
    return type(value) in (int, float) and math.isfinite(value)


def amount(value):
    try:
        result = Decimal(str(value))
        if not result.is_finite() or result < Decimal('0.01') or result >= Decimal('1e15') or result.as_tuple().exponent < -2:
            raise ValueError()
        return float(result)
    except (InvalidOperation, ValueError):
        raise SimulationError('Amount must be positive, with at most two decimal places.') from None


class Dataset:
    def __init__(self, directory):
        self.directory = Path(directory)
        self.rows, self.by_id, self.groups, self.features = [], {}, {0: [], 1: []}, []
        self.cases, self.model_version, self.rules_version = [], None, None
        self.metadata = {'split':'Not documented by supplier','customerAssignment':'Synthetic customer pool, independent of dataset identity'}
        self.unavailable = None
        try:
            schema = json.loads((self.directory / 'feature_schema.json').read_text())
            self.features = schema['features']
            if not isinstance(self.features, list) or not 1 <= len(self.features) <= 64 or any(
                not isinstance(k, str) or not k or len(k) > 100 or k.lower() in ('label', 'class', 'groundtruth') for k in self.features
            ) or len(set(self.features)) != len(self.features):
                raise ValueError('Invalid feature schema')
            with (self.directory / 'sample_transactions.jsonl').open() as source:
                for line in source:
                    if not line.strip():
                        continue
                    row = json.loads(line)
                    if set(row) != {'id', 'amount', 'features', 'label'} or type(row['label']) is not int or row['label'] not in (0, 1):
                        raise ValueError('Invalid sample')
                    if type(row['id']) not in (int, str) or str(row['id']) in self.by_id:
                        raise ValueError('Duplicate or invalid sample ID')
                    row['amount'] = amount(row['amount'])
                    self.validate_features(row['features'])
                    self.rows.append(row)
                    self.by_id[str(row['id'])] = row
                    self.groups[row['label']].append(row)
                    if len(self.rows) > 100000:
                        raise ValueError('Dataset exceeds 100000 samples')
            if not self.rows:
                raise ValueError('Empty sample file')
            metadata = self.directory / 'dataset_metadata.json'
            if metadata.exists():
                supplied = json.loads(metadata.read_text())
                self.metadata.update({k:supplied[k] for k in ('source','license','split','seed','customerAssignment') if k in supplied})
            known = self.directory / 'known_cases.json'
            if known.exists():
                manifest = json.loads(known.read_text())
                self.model_version, self.rules_version = manifest.get('modelVersion'), manifest.get('rulesVersion')
                self.cases = manifest['cases']
                if not isinstance(self.cases,list) or len(self.cases)>100:
                    raise ValueError('Invalid known-case list')
                ids = set()
                for case in self.cases:
                    if not isinstance(case.get('id'), str) or not re.fullmatch(r'[A-Za-z0-9_-]{1,80}',case['id']) or case['id'] in ids or str(case.get('sampleId')) not in self.by_id:
                        raise ValueError('Invalid known case')
                    if case.get('kind', 'sample') not in ('sample', 'replay', 'conflict', 'invalid-currency', 'invalid-features', 'unknown-customer'):
                        raise ValueError('Unsupported known-case kind')
                    if not isinstance(case.get('expected'), dict) or not case['expected'] or not set(case['expected']) <= {'httpStatus','decision','reason','error'}:
                        raise ValueError('Missing expectation')
                    for key,value in case['expected'].items():
                        if key=='httpStatus':
                            if type(value) is not int or not 100<=value<=599: raise ValueError('Invalid expected status')
                        elif not isinstance(value,str) or not re.fullmatch('[A-Z_]{1,80}',value):
                            raise ValueError('Invalid expected result')
                    if 'title' in case and (not isinstance(case['title'],str) or len(case['title'])>200):
                        raise ValueError('Invalid title')
                    ids.add(case['id'])
        except (OSError, ValueError, KeyError, TypeError, SimulationError):
            self.unavailable = 'ML-team data is missing or invalid. Supply feature_schema.json and sample_transactions.jsonl; see simulator/README.md.'
            self.rows, self.by_id, self.groups, self.cases, self.features = [], {}, {0: [], 1: []}, [], []

    def require(self):
        if self.unavailable:
            raise SimulationError(self.unavailable, 503, 'DATASET_UNAVAILABLE')

    def validate_features(self, features):
        if not isinstance(features, dict) or set(features) != set(self.features) or not all(numeric(v) for v in features.values()):
            raise SimulationError('Features must exactly match the supplied schema and contain finite numbers.')

    def choose(self, rng, profile=None, sample_id=None):
        self.require()
        if sample_id is not None:
            row = self.by_id.get(str(sample_id))
            if row is None:
                raise SimulationError('Unknown sample ID.')
            return row
        group = self.rows if profile is None else self.groups[1 if profile == 'FRAUD' else 0]
        if not group:
            raise SimulationError('The dataset contains no samples for this profile.', 422)
        return rng.choice(group)

    def manual(self, request, rng=None):
        self.require()
        rng = rng or random.Random()
        if request.get('source', 'SAMPLE') == 'CUSTOM':
            features = dict(request.get('features') or {})
            self.validate_features(features)
            value, truth, adjusted = amount(request.get('amount')), 'UNKNOWN', False
        else:
            row = self.choose(rng, request.get('profile'), request.get('sampleId'))
            features = dict(row['features'])
            value = amount(request['amount']) if request.get('amount') is not None else row['amount']
            truth, adjusted = ('FRAUD' if row['label'] else 'LEGIT'), value != row['amount']
        if 'Amount' in features and features['Amount'] != value:
            features['Amount'], adjusted = value, True
        if adjusted:
            truth = 'UNKNOWN'
        return features, value, truth, adjusted
