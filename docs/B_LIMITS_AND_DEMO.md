# Person B: known limits and demo script

Services covered: api-gateway, auth-service, customer-service, audit-service, notification-service. Everything below
was read in the code and configuration of `main` (2027-01-02). Rule to test table: `B_RULES_TRACEABILITY.md`.

## Known limits

| # | Limit | Why it is like this | What it means |
| --- | --- | --- | --- |
| 1 | An access token stays valid until it expires (15 minutes) after the account is disabled or after logout | access tokens are verified offline by every service, with the public key only | disabling an account stops `refresh` at once, not the calls already authorised |
| 2 | Five wrong passwords lock the account for 15 minutes | protects against guessing | someone who knows an email can lock that account; the gateway quota (10 logins per minute per IP) slows this down |
| 3 | Gateway quotas are counted per replica, in memory | no shared store | with two replicas a user can make up to twice the quota; quotas start again at zero when a pod restarts |
| 4 | Refresh tokens that have expired are not deleted | no purge job was written | the table only grows (small at school scale) |
| 5 | Processed events of customer-service (`processed_evaluations`) are not deleted | no purge job was written | same; the retention must stay longer than the longest possible replay if a purge is added |
| 6 | The audit log is never deleted | append-only by design (trigger, rights) | it grows without limit; archiving would need the owner role |
| 7 | E-mail is optional (`NOTIFICATIONS_EMAIL_ENABLED=false` by default) and tried 3 times | the dashboard row is the notification | an e-mail can be lost; the notification stays visible in the dashboard |
| 8 | The read state of a notification is shared by the whole team | chosen design | when one analyst reads it, it is read for everyone |
| 9 | The alert webhook uses one shared secret (`ALERT_WEBHOOK_TOKEN`) | simple and compared in constant time | no rotation procedure; it is also restricted by a NetworkPolicy (DevOps) |
| 10 | Signing key rotation is manual | one active `kid` (`JWT_ACTIVE_KID`) | the new public key must reach every service before the new `kid` is used |
| 11 | PostgreSQL and RabbitMQ are single instances | infrastructure choice | a database or broker outage stops the matching function (see the readiness rules) |
| 12 | `X-Served-By` is sent by transaction-service on every response | set in A's `TraceIdFilter`, no switch | the pod name is visible to clients; to report to Acher |
| 13 | No load test has measured these services yet | the k6 baseline is DevOps work (INF13) | no p50 or p95 is claimed |

## Demo script (about 8 minutes)

Use the team demo (`python3 scripts/team_demo.py`, see `BACKEND_DELIVERY.md`). Gateway: `http://localhost:18080`,
management port: `http://localhost:19090`. On Windows, run everything in WSL2: the start script does not work in
PowerShell. Steps 1 to 6 were run on 2027-01-02 on Windows with WSL2 and Docker Desktop; steps 7 to 12 were not.
Passwords come from your own `.env`: never type them in a command line that
is kept in the shell history, and never show them on screen. The commands below read them with `read -rs`.

```bash
GW=http://localhost:18080
read -rsp "Admin password: " ADMIN_PW; echo
read -rsp "Analyst password: " ANALYST_PW; echo
login() { curl -s -X POST "$GW/api/v1/auth/login" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$1\",\"password\":\"$2\"}"; }
ADMIN=$(login admin@bank.internal "$ADMIN_PW" | jq -r .accessToken)
ANALYST=$(login analyst1@bank.internal "$ANALYST_PW" | jq -r .accessToken)
```

| Step | What you do | What to see | Rule shown |
| --- | --- | --- | --- |
| 1. Login | the two `login` calls above | a token signed with RS256; the body never contains a password | AUTH-R4, AUTH-R1 |
| 2. No token | `curl -i $GW/api/v1/customers/C-1` | `401` in the common error format, with `X-Trace-Id` | GW-R2, GW-R6 |
| 3. Wrong role | `curl -i -H "Authorization: Bearer $ANALYST" $GW/api/v1/audit` | `403` | GW-R4 |
| 4. Unknown path | `curl -i -H "Authorization: Bearer $ADMIN" $GW/api/v1/unknown` | `403`, not routed | GW-R1 |
| 5. Internal route | `curl -i -H "Authorization: Bearer $ADMIN" $GW/internal/alerts` | `404`, the request never reaches the service (other `/internal/**` paths answer `403`) | NOT-R7 |
| 6. Quota | send 12 logins with an **unknown** email: `for i in $(seq 12); do curl -s -o /dev/null -w '%{http_code}\n' -X POST $GW/api/v1/auth/login -H 'Content-Type: application/json' -d '{"email":"nobody@example.test","password":"x"}'; done` | `401`, then `429` with `Retry-After`. The quota is 10 per minute and the real logins of step 1 count in it, so `429` comes before the eleventh call | GW-R8, AUTH-R3 |
| 7. Decisions | in the console, **Simulator, Known cases**, run `block` and `review` | two transactions; the `review` one opens a case | A's flow |
| 8. Notification | `curl -s -H "Authorization: Bearer $ANALYST" "$GW/api/v1/notifications?unread=true"` | a `BLOCK` and a `REVIEW` notification (with `caseId`) | NOT-R1, NOT-R6 |
| 9. Audit | `curl -s -H "Authorization: Bearer $ADMIN" $GW/api/v1/audit/transactions/<transactionId>` | the history in time order, no e-mail, no feature values | AUD-R4, AUD-R9 |
| 10. Append only | run the SQL `UPDATE` on `audit_log` as the table owner (psql in the database pod) | refused by the trigger | AUD-R1 |
| 11. Customer profile | `curl -s -H "Authorization: Bearer $ANALYST" $GW/api/v1/customers/<customerId>/risk-profile` | the counters went up after step 7 | CUS-R8, CUS-R9 |
| 12. Alert webhook | post an Alertmanager style body to `notification-service` `/internal/alerts` with the header `Authorization: Bearer <ALERT_WEBHOOK_TOKEN>` (value from the cluster Secret) | `204`; the alert appears in step 8's list; the same call again adds nothing; a `resolved` alert adds nothing | NOT-R7 to NOT-R9 |

Use an unknown email in step 6: wrong passwords on a real account would lock it for 15 minutes (limit 2).
Step 10 needs direct access to the database pod, so show it on the cluster only if DevOps allows it.
Step 12 needs the Alertmanager to be deployed (INF12) to show it with a real alert.

## Before the demo

- Check `/actuator/health/readiness` on the management port `19090`.
- Have one `block` and one `review` transaction already created, in case the simulator is slow.
- Keep the terminal output free of passwords and tokens: blur or clear the screen before sharing.
