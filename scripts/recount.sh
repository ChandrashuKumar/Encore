#!/usr/bin/env bash
# T-3: recounts every ping in Kafka and compares the result with Redis and PostgreSQL.
# Runs the recount tool on this machine, through the ports docker-compose.yml publishes
# (Kafka 9094, Redis 6379, PostgreSQL 5433). Exit code 0 means VERDICT PASS.
set -euo pipefail
cd "$(dirname "$0")/.."

echo "== recount: reading every ping in Kafka and comparing with Redis and PostgreSQL"
./gradlew -q recount
