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
