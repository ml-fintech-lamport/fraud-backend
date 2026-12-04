"""Select real held-out rows using the ML team's explicit feature schema."""
import argparse
import csv
import json
from pathlib import Path
import random
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from simulator.data import amount, numeric, SimulationError


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--input', required=True)
    p.add_argument('--schema', required=True)
    p.add_argument('--output', default='simulator/data/sample_transactions.jsonl')
    p.add_argument('--label-column', default='Class')
    p.add_argument('--amount-column', default='Amount')
    p.add_argument('--exclude', nargs='*', default=['Time'])
    p.add_argument('--n-legit', type=int, default=2000)
    p.add_argument('--n-fraud', type=int, default=200)
    p.add_argument('--seed', type=int, default=1)
    p.add_argument('--source', required=True, help='Dataset source citation/URL supplied by the ML team')
    p.add_argument('--license', required=True, help='Verified dataset license')
    p.add_argument('--held-out-test', action='store_true', required=True, help='Confirm this CSV is the ML team held-out test split')
    args = p.parse_args()
    schema = json.loads(Path(args.schema).read_text())
    features = schema['features']
    if args.label_column in features or set(features) & set(args.exclude) or not features or len(features) > 64:
        p.error('Schema includes an excluded/label column or exceeds 64 features.')
    if min(args.n_legit,args.n_fraud) < 0 or not 1 <= args.n_legit + args.n_fraud <= 100000:
        p.error('Sample counts must be nonnegative and total 1..100000.')
    rng, selected, seen = random.Random(args.seed), {0:[],1:[]}, {0:0,1:0}
    counts = {0:args.n_legit,1:args.n_fraud}
    with Path(args.input).open(newline='') as source:
        for index, row in enumerate(csv.DictReader(source),1):
            label = int(row[args.label_column])
            if label not in counts: raise SimulationError('Labels must be 0 or 1.')
            values = {key:float(row[key]) for key in features}
            if not all(numeric(v) for v in values.values()): raise SimulationError('Nonfinite CSV feature.')
            sample = {'id':index,'amount':amount(row[args.amount_column]),'features':values,'label':label}
            seen[label] += 1
            if len(selected[label]) < counts[label]: selected[label].append(sample)
            else:
                slot = rng.randrange(seen[label])
                if slot < counts[label]: selected[label][slot] = sample
    if any(len(selected[label]) < counts[label] for label in counts): p.error('Insufficient held-out rows for requested class counts.')
    output = Path(args.output)
    output.parent.mkdir(parents=True,exist_ok=True)
    samples = selected[0] + selected[1]
    rng.shuffle(samples)
    output.write_text(''.join(json.dumps(row,allow_nan=False)+'\n' for row in samples))
    (output.parent/'feature_schema.json').write_text(json.dumps(schema,indent=2)+'\n')
    (output.parent/'dataset_metadata.json').write_text(json.dumps({'source':args.source,'license':args.license,
        'split':'held-out test (asserted by supplier)','seed':args.seed,'selected':counts,
        'customerAssignment':'Synthetic IDs C-0001 through C-1000, independent of dataset identity'},indent=2)+'\n')
    print(f'Prepared {len(samples)} real held-out samples. Labels remain simulator-local.')


if __name__ == '__main__':
    main()
