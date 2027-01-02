#!/usr/bin/env bash
# T-7 (FR-9): rebuilds every count from Kafka alone and checks that the result is identical.
#   1. Exports every curve from Redis and from PostgreSQL.
#   2. Stops the app, empties Redis, and empties the curve and flush_checkpoint tables.
#   3. Moves the consumer group encore-worker back to position 0 of every partition. With both
#      stores empty, RecoveryOnStartup sees a first start and moves nothing, so this step is needed.
#   4. Starts the app and waits until the worker has processed every ping (lag 0 on every partition).
#   5. Waits for one FlushJob copy, exports again, and compares the two exports.
# Prints the rebuild time: from the app start to the moment the worker had processed every ping.
# Exit code 0 means the exports are identical.
set -euo pipefail
cd "$(dirname "$0")/.."
# Git Bash on Windows turns /opt/kafka/... into a Windows path; this stops it (no effect elsewhere).
export MSYS_NO_PATHCONV=1

out="build/replay"
mkdir -p "$out"

# Prints "videoId second count" for every curve:{videoId} hash in Redis, sorted.
export_redis() {
    for key in $(docker compose exec -T redis redis-cli --scan --pattern 'curve:*' | tr -d '\r'); do
        docker compose exec -T redis redis-cli hgetall "$key" | tr -d '\r' \
            | paste - - | awk -v video="${key#curve:}" '{ print video, $1, $2 }'
    done | sort
}

# Prints "videoId second count" for every row of the curve table, sorted the same way.
export_postgres() {
    docker compose exec -T postgres psql -U encore -d encore -At -F ' ' \
        -c "select video_id, second, watched from curve" | tr -d '\r' | sort
}

# Prints the sum of the LAG column for encore-worker, or "unknown" when a partition has no saved position.
group_lag() {
    docker compose exec -T kafka /opt/kafka/bin/kafka-consumer-groups.sh \
        --bootstrap-server localhost:9092 --describe --group encore-worker 2>/dev/null | tr -d '\r' \
        | awk '$2 == "pings" { if ($6 == "-") unknown = 1; else lag += $6 } END { print unknown ? "unknown" : lag + 0 }'
}

echo "== 1. exporting the curves before the replay"
export_redis > "$out/redis-before.txt"
export_postgres > "$out/postgres-before.txt"
echo "redis: $(wc -l < "$out/redis-before.txt") seconds, postgres: $(wc -l < "$out/postgres-before.txt") seconds"
if ! diff -q "$out/redis-before.txt" "$out/postgres-before.txt" > /dev/null; then
    echo "warning: Redis and PostgreSQL differ before the replay (FlushJob may be behind)"
fi

echo "== 2. stopping the app and emptying Redis and PostgreSQL"
docker compose stop app
docker compose exec -T redis redis-cli flushall
docker compose exec -T postgres psql -U encore -d encore -c "truncate curve, flush_checkpoint"

echo "== 3. moving the consumer group encore-worker back to position 0"
docker compose exec -T kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 \
    --group encore-worker --topic pings --reset-offsets --to-earliest --execute

echo "== 4. starting the app and waiting until every ping is processed"
started=$(date +%s.%N)
docker compose start app
sleep 3
while true; do
    lag=$(group_lag)
    if [ "$lag" = "0" ]; then break; fi
    # A Redis timeout in RecoveryOnStartup can stop the app at start; without this check the loop never ends.
    if [ -z "$(docker compose ps -q --status running app)" ]; then
        echo "the app exited while starting (see docker compose logs app); run docker compose start app, then this script again from step 4"
        exit 1
    fi
    sleep 0.5
done
finished=$(date +%s.%N)
rebuild=$(awk -v a="$started" -v b="$finished" 'BEGIN { printf "%.1f", b - a }')
echo "every ping processed; rebuild time ${rebuild} s (includes the app's own start)"

echo "== 5. waiting 15 s for one FlushJob copy, then exporting again"
sleep 15
export_redis > "$out/redis-after.txt"
export_postgres > "$out/postgres-after.txt"
echo "redis: $(wc -l < "$out/redis-after.txt") seconds, postgres: $(wc -l < "$out/postgres-after.txt") seconds"

result=0
if diff "$out/redis-before.txt" "$out/redis-after.txt" > "$out/redis.diff"; then
    echo "REDIS identical"
else
    echo "REDIS differs ($(grep -c '^[<>]' "$out/redis.diff") lines, see $out/redis.diff)"; result=1
fi
if diff "$out/postgres-before.txt" "$out/postgres-after.txt" > "$out/postgres.diff"; then
    echo "POSTGRES identical"
else
    echo "POSTGRES differs ($(grep -c '^[<>]' "$out/postgres.diff") lines, see $out/postgres.diff)"; result=1
fi
echo "REBUILD seconds=${rebuild}"
echo "VERDICT $([ "$result" = 0 ] && echo PASS || echo FAIL)"
exit "$result"
