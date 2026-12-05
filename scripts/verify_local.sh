#!/usr/bin/env bash
# Run the existing focused Java checks against the local Compose infrastructure.
set -euo pipefail
cd "$(dirname "$0")/.."

python3 scripts/init_local_env.py
set -a
. ./.env
set +a

docker compose up -d --wait postgres rabbitmq
export TEST_TRANSACTION_DB_URL=jdbc:postgresql://127.0.0.1:5432/transaction_db
export TEST_TRANSACTION_DB_USER=transaction_app
export TEST_TRANSACTION_DB_PASSWORD="$TRANSACTION_DB_PASSWORD"
export TEST_RISK_DB_URL=jdbc:postgresql://127.0.0.1:5432/risk_db
export TEST_RISK_DB_USER=risk_app
export TEST_RISK_DB_PASSWORD="$RISK_DB_PASSWORD"
export TEST_RABBIT_HOST=127.0.0.1
export TEST_RABBIT_PORT=5672
export TEST_RABBIT_USER="$RABBITMQ_USER"
export TEST_RABBIT_PASSWORD="$RABBITMQ_PASSWORD"
export TEST_RABBIT_VHOST=fraud
# Test applications use their own random schemas and explicitly enable the relay
# only for the combined check, regardless of the local app configuration.
export OUTBOX_ENABLED=false
./mvnw -B clean verify "$@"
