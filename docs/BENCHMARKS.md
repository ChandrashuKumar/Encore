# Encore — Benchmarks

Every measured result is recorded here, whether it met its target or missed it (NFR-11). Each entry says when and where it was measured and includes the raw output of the run. Targets are in `SPEC.md`; the tests are defined in the test catalogue in `ROADMAP.md`.

**Machine for all Phase 1 results:** one Windows 11 laptop, 12 logical CPUs, Docker Desktop with 7.6 GB of memory. Kafka, Redis and the application each run in a container under Docker Compose (`docker-compose.yml`, with memory limits of 1 GB, 768 MB and 1 GB). The client scripts run on the same machine (D-027).

---

## Phase 1

### T-1 — Single-viewer end to end · **PASS**

**Date:** 2026-12-19.
**Pass condition:** the curve matches the worked example in FR-3 exactly.
**Run:** the reference client plays the worked example at 10 times speed and sends every second ping twice:

```
node client/player.js --base http://localhost:8081 --video t1-1797699291 --viewer u-t1 --script "watch:30,rewind:20,watch:10,skip:300,watch:10" --speed 10 --retry-every 2
```

The curve was then read with `GET /v1/curve/t1-1797699291` and compared with the expected curve at every one of its 21,600 seconds.

**Result:** all 21,600 seconds match: seconds 10–19 were watched once, 20–29 twice, 300–309 once, and every other second is zero. The rule counts match the FR-3 table, with the three retries ignored by R1.

```
session d5e88bcf-6511-422c-aecb-457cd06f9133, video t1-1797699291, viewer u-t1
ping #1 pos 10 (watch) -> 202
ping #2 pos 20 (watch) -> 202
ping #2 pos 20 (retry) -> 202
ping #3 pos 30 (watch) -> 202
ping #4 pos 20 (rewind) -> 202
ping #4 pos 20 (retry) -> 202
ping #5 pos 30 (watch) -> 202
ping #6 pos 300 (skip) -> 202
ping #6 pos 300 (retry) -> 202
ping #7 pos 310 (watch) -> 202
done: 7 pings, 0 not accepted
player exit: 0
== redis: 30 fields
length 21600 | non-zero: 10-19=1, 20-29=2, 300-309=1
T-1 PASS: all 21600 seconds match the worked example
== worker rule counts (whole run of this app)
encore_worker_pings_total{rule="R1"} 3.0
encore_worker_pings_total{rule="R2"} 1.0
encore_worker_pings_total{rule="R3"} 4.0
encore_worker_pings_total{rule="R4"} 2.0
```

### T-2 — Freshness at idle · **60.0 s**

**Date:** 2026-12-19.
**Requirement:** NFR-4, a ping is reflected in the curve within worker lag + 60 s. At idle, Phase 1 only records the number; the comparison with the target under load is made in Phase 3.
**Run:** a new video with no other viewers. The curve is read once, which builds its snapshot. Two pings are then sent at positions 10 and 20, so the second one credits seconds 10–19. Redis and the curve endpoint are polled until second 10 shows 1.

**Result:** the ping was counted in Redis 0.19 s after it was accepted (this includes one `docker exec` call to read Redis, so the worker lag itself is smaller; the worker-lag metric showed 0.018–0.028 s right afterwards). It became visible in the curve 60.04 s after it was accepted. Almost all of the delay is the snapshot refresh interval: the snapshot had been built 0.06 s before the pings were accepted, so this run shows close to the worst case at idle.

```
video t2-1797699329634
first read: second 10 = 0, snapshotAt 2026-12-19T16:55:29.709024505Z
pings accepted at 2026-12-19T16:55:29.764Z
counted in Redis after 0.192 s (worker lag plus one docker exec)
visible in the curve after 60.038 s (new snapshotAt 2026-12-19T16:56:29.794795352Z)
exit: 0
== worker lag right now
encore_worker_lag_seconds{partition="1"} 0.018
encore_worker_lag_seconds{partition="10"} 0.028
```

---

## Phase 2

**Machine:** the same laptop as Phase 1. PostgreSQL runs in a fourth container (memory limit 512 MB). The players and the recount tool run on the same machine (D-027). Every run below started from empty data (`docker compose down -v`) on 2026-12-30.

**Load used by every test:** `client/player.js` players running in parallel, 8 viewers on each of 3 videos, each viewer following one of six scripts: plain watching, a forward skip, two rewinds, a 3-second pause, a skip followed by a rewind, and a first ping far into the video. Every third viewer sends every third ping twice (`--retry-every 3`). The scripts are:

```
watch:300
watch:60,skip:400,watch:100
watch:50,rewind:20,watch:40,rewind:0,watch:30
watch:40,pause:3,watch:60
watch:100,skip:1000,watch:50,rewind:1010,watch:20
skip:500,watch:80,rewind:450,watch:60
```

### T-3 — Recount · **PASS**

**Pass condition:** the difference between the live counts and a recount of the log is zero (NFR-5).
**Run:** 24 players at `--speed 20`, then 72 players at once at `--speed 50` (three groups of 24, the second and third on new videos, the first reusing the same viewers with new sessions). All 2,112 pings were answered `202`. The recount ran 15 s after the last ping: `bash scripts/recount.sh`.

```
RECOUNT videos=9 pings=2112 seconds_compared=4770
REDIS mismatches=0
POSTGRES mismatches=0 lag_seconds=5
VERDICT PASS
```

### T-11 — PostgreSQL stopped · **PASS**

**Pass condition:** pings receive `202`, counting continues, and after recovery PostgreSQL matches Redis (FR-11). This run uses the light load above; the run under full load is in Phase 5.
**Run:** 24 players at `--speed 5` on 3 new videos. PostgreSQL was stopped 10 s after the players started (`docker compose stop postgres`) and started again 64 s later.

- All 528 pings were answered `202`.
- FlushJob logged `Flush failed, will retry next run` while PostgreSQL was down, and copied again after PostgreSQL came back.
- The recount after recovery:

```
RECOUNT videos=12 pings=2640 seconds_compared=6360
REDIS mismatches=0
POSTGRES mismatches=0 lag_seconds=3
VERDICT PASS
```

**Reads.** `GET /v1/curve/t11-a` during the outage returned `500`, as decided in D-017: the three videos were new, PostgreSQL stopped before FlushJob's first run, so they had no `loaded:` marker yet, and a video without a marker is built from PostgreSQL only. With PostgreSQL stopped a second time, after the markers existed, `t3-a` and `t11-a` both returned `200`.

### T-7 — Replay · **PASS**, rebuild time **13.9 s**

**Pass condition:** after emptying Redis and PostgreSQL and replaying the log from the start, the exports are identical (FR-9).
**Run:** `bash scripts/replay.sh`, after T-3 and T-11, over the 2,640 pings in the log (12 videos, 6,360 non-zero seconds).

```
== 1. exporting the curves before the replay
redis: 6360 seconds, postgres: 6360 seconds
== 2. stopping the app and emptying Redis and PostgreSQL
== 3. moving the consumer group encore-worker back to position 0
== 4. starting the app and waiting until every ping is processed
every ping processed; rebuild time 13.9 s (includes the app's own start)
== 5. waiting 15 s for one FlushJob copy, then exporting again
redis: 6360 seconds, postgres: 6360 seconds
REDIS identical
POSTGRES identical
REBUILD seconds=13.9
VERDICT PASS
```

The 13.9 s includes the app's start (7.5 s by Spring Boot's own log line, `Started EncoreApplication in 7.477 seconds`), so processing the 2,640 pings took about 6 s.