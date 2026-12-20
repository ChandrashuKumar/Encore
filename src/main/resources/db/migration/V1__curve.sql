-- The lasting copy of every video's watched counts, one row per (video, second) (D-014).
-- The flush job copies each changed video here from Redis every 10 seconds.

create table curve (
    video_id    text        not null,
    second      integer     not null,
    watched     bigint      not null,
    updated_at  timestamptz not null default now(),
    primary key (video_id, second)
);
