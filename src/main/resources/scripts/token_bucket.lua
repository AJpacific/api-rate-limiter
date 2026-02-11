local key = KEYS[1]
local capacity = tonumber(ARGV[1])       -- max tokens (burst capacity)
local refill_rate = tonumber(ARGV[2])    -- tokens added per second
local now = tonumber(ARGV[3])            -- current time in milliseconds

-- Retrieve current bucket state
local bucket = redis.call('HMGET', key, 'tokens', 'last_refill')
local tokens = tonumber(bucket[1])
local last_refill = tonumber(bucket[2])

-- Initialize bucket if it doesn't exist
if tokens == nil then
    tokens = capacity
    last_refill = now
end

-- Calculate tokens to add based on elapsed time
local elapsed_ms = now - last_refill
local tokens_to_add = (elapsed_ms / 1000.0) * refill_rate
tokens = math.min(capacity, tokens + tokens_to_add)
last_refill = now

if tokens >= 1 then
    -- Consume one token
    tokens = tokens - 1
    redis.call('HSET', key, 'tokens', tokens, 'last_refill', last_refill)
    -- Set expiry to prevent stale keys (capacity / refill_rate * 2 seconds)
    local ttl_ms = math.ceil((capacity / refill_rate) * 2000)
    redis.call('PEXPIRE', key, ttl_ms)

    -- Return: allowed, remaining tokens (floored), reset time (ms when next token available)
    local reset_time = now + math.ceil(1000 / refill_rate)
    return {1, math.floor(tokens), reset_time}
else
    -- Not enough tokens
    redis.call('HSET', key, 'tokens', tokens, 'last_refill', last_refill)
    local ttl_ms = math.ceil((capacity / refill_rate) * 2000)
    redis.call('PEXPIRE', key, ttl_ms)

    -- Calculate when next token will be available
    local deficit = 1 - tokens
    local wait_ms = math.ceil((deficit / refill_rate) * 1000)
    local reset_time = now + wait_ms

    return {0, 0, reset_time}
end
