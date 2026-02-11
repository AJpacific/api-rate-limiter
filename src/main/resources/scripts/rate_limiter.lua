local key = KEYS[1]
local limit = tonumber(ARGV[1])
local window_ms = tonumber(ARGV[2])
local current_time = tonumber(ARGV[3])
local request_id = ARGV[4]

-- 1. Remove all entries outside the sliding window
redis.call('ZREMRANGEBYSCORE', key, 0, current_time - window_ms)

-- 2. Count remaining entries in the current window
local current_count = redis.call('ZCARD', key)

if current_count < limit then
    -- 3. Add entry with unique member (prevents same-millisecond collision)
    redis.call('ZADD', key, current_time, current_time .. ':' .. request_id)
    redis.call('PEXPIRE', key, window_ms + 1000)

    -- Return: allowed flag, remaining requests, window reset time
    return {1, limit - current_count - 1, current_time + window_ms}
else
    -- Get the oldest entry's score to calculate reset time
    local oldest = redis.call('ZRANGE', key, 0, 0, 'WITHSCORES')
    local reset_time = tonumber(oldest[2]) + window_ms

    -- Return: denied flag, 0 remaining, reset time
    return {0, 0, reset_time}
end