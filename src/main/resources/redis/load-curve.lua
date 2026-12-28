-- Adds a video's counts from PostgreSQL to its Redis curve, once, and marks the video as loaded
-- (D-015). Redis runs the whole script as a single command, so two runs for the same video can never
-- overlap: the second one finds the marker and changes nothing.
--
-- The counts are added (HINCRBY), not written over (HSET). Redis may already hold credits for this
-- video that arrived while postgres was down; adding keeps them.
--
-- Sent by RedisCurveStore.loadCurve:
--   KEYS[1] = 'curve:vid-1'     the video's curve
--   KEYS[2] = 'loaded:vid-1'    the video's marker
--   ARGV[1] = '86400'           the expiry of both keys, in seconds (encore.curve.idle-ttl)
--   ARGV[2], ARGV[3], ...       the counts from PostgreSQL, second and count taking turns:
--                               '20', '150', '21', '148', ...  (nothing at all for a new video)
--
-- Returns 1 if it loaded the video, 0 if the video was already loaded.



if redis.call('EXISTS', KEYS[2]) == 1 then
    return 0
end

for i = 2, #ARGV, 2 do
    redis.call('HINCRBY', KEYS[1], ARGV[i], ARGV[i + 1])
end

redis.call('SET', KEYS[2], '1', 'EX', ARGV[1])

redis.call('EXPIRE', KEYS[1], ARGV[1])

return 1
