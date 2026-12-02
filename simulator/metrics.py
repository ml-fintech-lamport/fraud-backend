"""Prometheus exposition with bounded labels and cumulative histogram buckets."""
from collections import Counter
import json


def render(statistics, manual, active):
    statuses,decisions,buckets=Counter(),Counter(),Counter()
    count=total=0
    for stats in statistics:
        with stats.lock:
            statuses.update(stats.statuses); decisions.update(stats.labels); buckets.update(stats.buckets)
            count+=stats.requests; total+=stats.latency_sum
    lines=['# TYPE sim_requests_total counter']
    lines += [f'sim_requests_total{{status={json.dumps(k)}}} {v}' for k,v in statuses.items()]
    lines += ['# TYPE sim_decisions_total counter']
    for (decision,reason,truth),value in decisions.items():
        lines.append(f'sim_decisions_total{{decision={json.dumps(decision)},reason={json.dumps(reason)},truth={json.dumps(truth)}}} {value}')
    lines += ['# TYPE sim_manual_total counter']
    for (decision,reason,status),value in manual.items():
        lines.append(f'sim_manual_total{{decision={json.dumps(decision)},reason={json.dumps(reason)},status={json.dumps(status)}}} {value}')
    lines += ['# TYPE sim_latency_seconds histogram']
    for bound in (.05,.1,.25,.5,1,2.5,5,10,float('inf')):
        label='+Inf' if bound==float('inf') else str(bound)
        lines.append(f'sim_latency_seconds_bucket{{le="{label}"}} {buckets[bound]}')
    lines += [f'sim_latency_seconds_sum {total}',f'sim_latency_seconds_count {count}', '# TYPE sim_run_active gauge',f'sim_run_active {int(active)}']
    return '\n'.join(lines)+'\n'
