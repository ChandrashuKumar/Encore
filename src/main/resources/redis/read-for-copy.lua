-- Reads the counts of every changed video and the offsets hash, for FlushJob (D-014). Redis runs the
-- whole script as a single command, so no other command can change them while it reads.
--
-- Sent by RedisFlushReader:
--   KEYS[1] = 'dirty'          videos changed since the last copy
--   KEYS[2] = 'dirty:copying'  videos being copied, including any left over from a failed copy
--   KEYS[3] = 'offsets'        for each partition, the last ping whose effects are in Redis
--   ARGV[1] = 'curve:'         the start of every curve key
--
-- Returns {curves, offsets}:
--   curves  = { {'vid-1', {'20', '150', '21', '148'}}, ... }   one pair per video, counts as HGETALL gives them
--   offsets = {'0', '48210', '1', '47995', ...}                partition and position taking turns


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
