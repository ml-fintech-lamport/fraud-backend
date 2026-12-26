"""Unit tests of the dataset boundary (simulator/data.py), on synthetic fixtures written to a temp folder."""
import json
import random
import tempfile
import unittest
from pathlib import Path

from simulator.data import Dataset, SimulationError, amount, numeric

SCHEMA = {'features': ['probability', 'Amount']}
LEGIT = {'id': 1, 'amount': 10, 'features': {'probability': .1, 'Amount': 10}, 'label': 0}
FRAUD = {'id': 'f2', 'amount': 20.5, 'features': {'probability': .9, 'Amount': 20.5}, 'label': 1}


class DatasetFixture(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.addCleanup(self.temp.cleanup)

    def write(self, name, content):
        text = content if isinstance(content, str) else json.dumps(content)
        (self.root / name).write_text(text)

    def build(self, rows=(LEGIT, FRAUD), schema=SCHEMA, **extra):
        self.write('feature_schema.json', schema)
        self.write('sample_transactions.jsonl', ''.join(json.dumps(r) + '\n' for r in rows))
        files = {'metadata': 'dataset_metadata.json', 'known': 'known_cases.json'}
        for name, content in extra.items():
            self.write(files[name], content)
        return Dataset(self.root)

    def assertUnavailable(self, dataset):
        self.assertIsNotNone(dataset.unavailable)
        self.assertEqual([], dataset.rows)
        self.assertEqual([], dataset.features)
        self.assertEqual({0: [], 1: []}, dataset.groups)
        with self.assertRaises(SimulationError) as caught:
            dataset.require()
        self.assertEqual((503, 'DATASET_UNAVAILABLE'), (caught.exception.status, caught.exception.code))


class ValueHelpersTest(unittest.TestCase):
    def test_numeric_accepts_only_finite_int_and_float(self):
        for value in (0, 1, -2.5, 1e9):
            self.assertTrue(numeric(value), value)
        for value in (True, '1', None, float('nan'), float('inf'), -float('inf'), [1]):
            self.assertFalse(numeric(value), value)

    def test_amount_accepts_up_to_two_decimals(self):
        self.assertEqual(0.01, amount('0.01'))
        self.assertEqual(12.5, amount(12.5))
        self.assertEqual(100.0, amount(100))
        self.assertEqual(999999999999999.0, amount('999999999999999'))

    def test_amount_rejects_everything_else(self):
        for value in (0, '0.00', -1, '0.001', 1.005, '1e15', 10 ** 15, 'abc', None, 'NaN', 'Infinity', ''):
            with self.assertRaises(SimulationError, msg=repr(value)) as caught:
                amount(value)
            self.assertEqual((400, 'VALIDATION_ERROR'), (caught.exception.status, caught.exception.code))

    def test_error_carries_status_and_code(self):
        error = SimulationError('boom', 422, 'X')
        self.assertEqual(('boom', 422, 'X'), (str(error), error.status, error.code))
        self.assertEqual((400, 'VALIDATION_ERROR'), (SimulationError('m').status, SimulationError('m').code))


class LoadingTest(DatasetFixture):
    def test_valid_files_are_loaded_and_grouped_by_label(self):
        dataset = self.build()
        self.assertIsNone(dataset.unavailable)
        self.assertEqual(['probability', 'Amount'], dataset.features)
        self.assertEqual(2, len(dataset.rows))
        self.assertEqual([1], [r['id'] for r in dataset.groups[0]])
        self.assertEqual(['f2'], [r['id'] for r in dataset.groups[1]])
        self.assertEqual(20.5, dataset.by_id['f2']['amount'])
        self.assertIn('1', dataset.by_id)
        self.assertIsNone(dataset.model_version)
        self.assertEqual('Not documented by supplier', dataset.metadata['split'])
        dataset.require()

    def test_blank_lines_are_ignored(self):
        self.write('feature_schema.json', SCHEMA)
        self.write('sample_transactions.jsonl', '\n' + json.dumps(LEGIT) + '\n   \n')
        self.assertEqual(1, len(Dataset(self.root).rows))

    def test_missing_folder_or_files_make_the_dataset_unavailable(self):
        self.assertUnavailable(Dataset(self.root / 'nope'))
        self.write('feature_schema.json', SCHEMA)
        self.assertUnavailable(Dataset(self.root))

    def test_invalid_schemas_are_rejected(self):
        for schema in ({'features': []}, {'features': 'amount'}, {'features': ['a', 'a']}, {'features': ['']},
                       {'features': [1]}, {'features': ['label']}, {'features': ['Class']},
                       {'features': ['GroundTruth']}, {'features': ['x' * 101]},
                       {'features': [f'f{i}' for i in range(65)]}, {'other': []}):
            with self.subTest(schema=schema):
                self.assertUnavailable(self.build(schema=schema))

    def test_invalid_rows_are_rejected(self):
        bad_rows = [
            {**LEGIT, 'extra': 1},
            {key: value for key, value in LEGIT.items() if key != 'label'},
            {**LEGIT, 'label': 2},
            {**LEGIT, 'label': True},
            {**LEGIT, 'label': '1'},
            {**LEGIT, 'id': 1.5},
            {**LEGIT, 'amount': 0},
            {**LEGIT, 'amount': 'x'},
            {**LEGIT, 'features': {'probability': .1}},
            {**LEGIT, 'features': {'probability': .1, 'Amount': 'ten'}},
            {**LEGIT, 'features': {'probability': .1, 'Amount': 1, 'Time': 2}},
            {**LEGIT, 'features': [1, 2]},
        ]
        for row in bad_rows:
            with self.subTest(row=row):
                self.assertUnavailable(self.build(rows=[row]))

    def test_duplicate_ids_empty_files_and_bad_json_are_rejected(self):
        self.assertUnavailable(self.build(rows=[LEGIT, {**FRAUD, 'id': '1'}]))
        self.assertUnavailable(self.build(rows=[]))
        self.write('feature_schema.json', SCHEMA)
        self.write('sample_transactions.jsonl', '{not json}\n')
        self.assertUnavailable(Dataset(self.root))

    def test_a_dataset_above_the_row_limit_is_rejected(self):
        self.write('feature_schema.json', {'features': ['Amount']})
        line = json.dumps({'id': 0, 'amount': 1, 'features': {'Amount': 1}, 'label': 0})
        rows = []
        for i in range(100001):
            rows.append(line.replace('"id": 0', f'"id": {i}'))
        self.write('sample_transactions.jsonl', '\n'.join(rows))
        self.assertUnavailable(Dataset(self.root))

    def test_metadata_keeps_only_the_known_keys(self):
        dataset = self.build(metadata={'source': 'ML team', 'license': 'internal', 'seed': 7, 'secret': 'ignored'})
        self.assertEqual('ML team', dataset.metadata['source'])
        self.assertEqual(7, dataset.metadata['seed'])
        self.assertNotIn('secret', dataset.metadata)
        self.assertEqual('Not documented by supplier', dataset.metadata['split'])

    def test_unreadable_metadata_makes_the_dataset_unavailable(self):
        self.assertUnavailable(self.build(metadata='[broken'))


class KnownCasesTest(DatasetFixture):
    def case(self, **changes):
        return {'id': 'case-1', 'sampleId': 1, 'expected': {'httpStatus': 200, 'decision': 'APPROVE'}, **changes}

    def manifest(self, *cases, **top):
        return {'modelVersion': 'm1', 'rulesVersion': 'r1', 'cases': list(cases), **top}

    def test_a_valid_manifest_is_loaded(self):
        dataset = self.build(known=self.manifest(self.case(title='A title', kind='replay'),
                                                  self.case(id='case_2', sampleId='f2',
                                                            expected={'reason': 'LOW_RISK', 'error': 'SOME_ERROR'})))
        self.assertIsNone(dataset.unavailable)
        self.assertEqual(['case-1', 'case_2'], [c['id'] for c in dataset.cases])
        self.assertEqual(('m1', 'r1'), (dataset.model_version, dataset.rules_version))

    def test_invalid_manifests_are_rejected(self):
        invalid = {
            'cases is not a list': {'cases': 'x'},
            'too many cases': {'cases': [self.case(id=f'c{i}') for i in range(101)]},
            'bad id characters': self.manifest(self.case(id='bad id!')),
            'non string id': self.manifest(self.case(id=5)),
            'duplicate id': self.manifest(self.case(), self.case()),
            'unknown sample': self.manifest(self.case(sampleId=99)),
            'unsupported kind': self.manifest(self.case(kind='teleport')),
            'no expectation': self.manifest(self.case(expected={})),
            'expectation not a dict': self.manifest(self.case(expected=['x'])),
            'unknown expectation key': self.manifest(self.case(expected={'colour': 'RED'})),
            'status not an int': self.manifest(self.case(expected={'httpStatus': '200'})),
            'status out of range': self.manifest(self.case(expected={'httpStatus': 99})),
            'status too high': self.manifest(self.case(expected={'httpStatus': 600})),
            'lowercase result': self.manifest(self.case(expected={'decision': 'approve'})),
            'result not a string': self.manifest(self.case(expected={'decision': 1})),
            'title not a string': self.manifest(self.case(title=3)),
            'title too long': self.manifest(self.case(title='t' * 201)),
            'missing cases key': {'modelVersion': 'm1'},
        }
        for name, manifest in invalid.items():
            with self.subTest(name):
                self.assertUnavailable(self.build(known=manifest))


class ChoosingAndManualTest(DatasetFixture):
    def setUp(self):
        super().setUp()
        self.dataset = self.build()

    def test_features_must_match_the_schema_exactly(self):
        self.dataset.validate_features({'probability': .5, 'Amount': 1})
        for features in ({'probability': .5}, {'probability': .5, 'Amount': 1, 'x': 2}, 'text', None,
                         {'probability': float('nan'), 'Amount': 1}, {'probability': .5, 'Amount': True}):
            with self.assertRaises(SimulationError, msg=repr(features)):
                self.dataset.validate_features(features)

    def test_choose_by_sample_id_accepts_int_or_string(self):
        self.assertEqual(1, self.dataset.choose(random.Random(1), sample_id=1)['id'])
        self.assertEqual(1, self.dataset.choose(random.Random(1), sample_id='1')['id'])
        with self.assertRaises(SimulationError) as caught:
            self.dataset.choose(random.Random(1), sample_id='nope')
        self.assertEqual(400, caught.exception.status)

    def test_choose_by_profile_uses_the_matching_group(self):
        rng = random.Random(3)
        self.assertEqual({'f2'}, {self.dataset.choose(rng, 'FRAUD')['id'] for _ in range(5)})
        self.assertEqual({1}, {self.dataset.choose(rng, 'LEGIT')['id'] for _ in range(5)})
        self.assertIn(self.dataset.choose(rng)['id'], (1, 'f2'))

    def test_a_profile_without_samples_is_a_422(self):
        only_legit = self.build(rows=[LEGIT])
        with self.assertRaises(SimulationError) as caught:
            only_legit.choose(random.Random(1), 'FRAUD')
        self.assertEqual(422, caught.exception.status)

    def test_an_unavailable_dataset_refuses_to_choose_or_build_manual_requests(self):
        broken = Dataset(self.root / 'missing')
        for call in (lambda: broken.choose(random.Random(1)), lambda: broken.manual({})):
            with self.assertRaises(SimulationError) as caught:
                call()
            self.assertEqual(503, caught.exception.status)

    def test_manual_sample_keeps_the_ground_truth_when_nothing_changes(self):
        features, value, truth, adjusted = self.dataset.manual({'sampleId': 'f2'})
        self.assertEqual((20.5, 'FRAUD', False), (value, truth, adjusted))
        self.assertEqual({'probability': .9, 'Amount': 20.5}, features)

    def test_manual_sample_with_another_amount_becomes_unknown_and_updates_the_feature(self):
        features, value, truth, adjusted = self.dataset.manual({'sampleId': 1, 'amount': 12})
        self.assertEqual((12.0, 'UNKNOWN', True), (value, truth, adjusted))
        self.assertEqual(12.0, features['Amount'])
        self.assertEqual(10, self.dataset.by_id['1']['features']['Amount'], 'the stored sample must not be altered')

    def test_manual_sample_with_the_same_amount_is_not_adjusted(self):
        _, value, truth, adjusted = self.dataset.manual({'sampleId': 1, 'amount': '10.00'})
        self.assertEqual((10.0, 'LEGIT', False), (value, truth, adjusted))

    def test_manual_sample_by_profile_defaults_to_the_sample_source(self):
        _, _, truth, _ = self.dataset.manual({'profile': 'FRAUD'}, random.Random(1))
        self.assertEqual('FRAUD', truth)
        self.dataset.manual({'sampleId': 1})  # no rng given: a fresh one is created

    def test_manual_custom_validates_features_and_amount(self):
        request = {'source': 'CUSTOM', 'features': {'probability': .3, 'Amount': 5}, 'amount': 5}
        features, value, truth, adjusted = self.dataset.manual(request)
        self.assertEqual(({'probability': .3, 'Amount': 5}, 5.0, 'UNKNOWN', False), (features, value, truth, adjusted))
        _, _, _, adjusted = self.dataset.manual({**request, 'amount': 7})
        self.assertTrue(adjusted, 'the Amount feature is aligned on the request amount')
        for bad in ({**request, 'features': {'probability': .3}}, {**request, 'features': None},
                    {**request, 'amount': None}, {**request, 'amount': 0}):
            with self.assertRaises(SimulationError, msg=repr(bad)):
                self.dataset.manual(bad)

    def test_manual_without_an_amount_feature_leaves_features_untouched(self):
        dataset = self.build(rows=[{'id': 1, 'amount': 10, 'features': {'p': .1}, 'label': 0}], schema={'features': ['p']})
        features, value, truth, adjusted = dataset.manual({'sampleId': 1, 'amount': 11})
        self.assertEqual(({'p': .1}, 11.0, 'UNKNOWN', True), (features, value, truth, adjusted))


if __name__ == '__main__':
    unittest.main()
