-- Each registered video's length (FR-4), and the premiere schedule (FR-7, FR-10).

create table video (
    video_id            text        primary key,
    duration_seconds    integer     not null
);

create table premiere (
    id                  bigserial   primary key,
    video_id            text        not null,
    starts_at           timestamptz not null,
    expected_peak_pps   integer     not null,
    created_at          timestamptz not null default now()
);

-- The scaling controller looks up premieres by start time every 10 seconds.
create index premiere_starts_at on premiere (starts_at);
