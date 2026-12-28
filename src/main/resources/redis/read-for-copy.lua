-- Reads the counts of every changed video and the offsets hash, for FlushJob (D-014). Redis runs the
-- whole script as a single command, so no other command can change the counts or the offsets hash
-- while this script reads the counts and the offsets hash.
--
-- This script copies only when every changed video has a loaded:{videoId} marker (D-015).
--
-- A video without a marker may hold only part of the video's counts in Redis. Writing those partial
-- counts over PostgreSQL would lose the counts that PostgreSQL already has.
--
-- Skipping only the video without a marker does not work either. The offsets hash would still be
-- copied, and the offsets hash includes the pings of the video without a marker. PostgreSQL would
-- then record those pings as saved, while the counts from those pings were not saved.
--
-- So when any changed video has no marker, this script changes nothing and returns false. FlushJob
-- loads the video without a marker on FlushJob's next run, and this script copies on that run.
--
-- Sent by RedisFlushReader:
--   KEYS[1] = 'dirty'          videos changed since the last copy
--   KEYS[2] = 'dirty:copying'  videos being copied, including any left over from a failed copy
--   KEYS[3] = 'offsets'        for each partition, the last ping whose effects are in Redis
--   ARGV[1] = 'curve:'         the start of every curve key
--   ARGV[2] = 'loaded:'        the start of every marker key
--
-- Returns {curves, offsets}, or nothing (false) when a changed video has no marker:
--   curves  = { {'vid-1', {'20', '150', '21', '148'}}, ... }   one pair per video, counts as HGETALL gives them
--   offsets = {'0', '48210', '1', '47995', ...}                partition and position taking turns


-- The marker check comes before SUNIONSTORE and DEL, so a stop here leaves 'dirty' unchanged.
-- Redis does not undo commands that already ran in a script.
local changed = redis.call('SMEMBERS', KEYS[1])
for i, videoId in ipairs(changed) do
    if redis.call('EXISTS', ARGV[2] .. videoId) == 0 then
        return false
    end
end

redis.call('SUNIONSTORE', KEYS[2], KEYS[1], KEYS[2])
redis.call('DEL', KEYS[1])

local videos = redis.call('SMEMBERS', KEYS[2])

local curves = {}
for i, videoId in ipairs(videos) do
    local counts = redis.call('HGETALL', ARGV[1] .. videoId)
    table.insert(curves, {videoId, counts})
end

-- Read in the same run as the counts above
local offsets = redis.call('HGETALL', KEYS[3])

return {curves, offsets}
