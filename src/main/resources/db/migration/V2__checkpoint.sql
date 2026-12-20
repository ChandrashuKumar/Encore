-- For each Kafka partition, the offset up to which the counts in curve are complete (D-014).
-- After a Redis loss, the worker rewinds each partition to its offset here (D-015, FR-12).

create table flush_checkpoint (
    partition       integer     primary key,
    kafka_offset    bigint      not null,
    flushed_at      timestamptz not null default now()
);
