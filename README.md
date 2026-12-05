# Antifraud backend

This repository delivers the P1 backend and the shared A/B integration for the FinTech antifraud platform. The React console is maintained in [fraud-frontend](https://github.com/ml-fintech-lamport/fraud-frontend). Docker Compose uses the released console image.

Start the team's isolated demo from this directory with Docker Compose, Python 3 and OpenSSL.

```bash
python3 scripts/team_demo.py
```

Open **http://localhost:15173** and sign in as `admin@bank.internal` with the generated `BOOTSTRAP_ADMIN_PASSWORD` in your local `.env`. Under **Simulator → Known cases**, run the three synthetic transactions. The gateway is at http://localhost:18080 and RabbitMQ management at http://localhost:15673. To stop and retain demo data, run `python3 scripts/team_demo.py stop`.

| Owner | Backend delivered |
| --- | --- |
| Person A | Transaction evaluation and idempotency, risk rules and analyst review, ML inference, reusable reliable publication |
| Person B | Gateway, authentication, customer profiles, append-only audit, dashboard and Alertmanager notifications |
| ML / data | Supplies trained artifacts, fitted preprocessing and uncertainty, reference predictions and held-out samples |

For standard setup, accounts, ports, routing keys, database roles, the ML boundary and verification commands, start with the [backend delivery guide](docs/BACKEND_DELIVERY.md). Frontend and DevOps can integrate against the [public HTTP contract](contracts/http/backend.v1.yaml), [internal interfaces](contracts/http/internal.v1.yaml) and [event schema](contracts/events/events.v1.json). The [project checklist](PROJECT_CHECKLIST.md) records ownership, evidence and outstanding team decisions.

The commit history includes the team's [original backend designs](https://github.com/2adnane/plateforme-antifraude-mlops).
