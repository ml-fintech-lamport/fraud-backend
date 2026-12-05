#!/usr/bin/env bash
# Safe on existing volumes: creates missing roles/databases and applies additive grants.
set -euo pipefail
cd "$(dirname "$0")/.."
python3 scripts/init_local_env.py
if [[ "${1:-}" == "--console" ]]; then
  python3 scripts/load_console_image.py
fi
docker compose up -d --wait postgres rabbitmq
docker compose exec -T postgres psql -U postgres -v ON_ERROR_STOP=1 -f /docker-entrypoint-initdb.d/02-fintech-databases.sql
docker compose exec -T postgres psql -U postgres -v ON_ERROR_STOP=1 -f /docker-entrypoint-initdb.d/03-event-services.sql
docker compose exec -T --user rabbitmq rabbitmq rabbitmqctl import_definitions /etc/rabbitmq/review-definitions.json
