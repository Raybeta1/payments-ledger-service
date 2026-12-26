-- Token bucket rate limiter, evaluated atomically inside Redis.
-- KEYS[1]  bucket key
-- ARGV[1]  capacity (max burst)
-- ARGV[2]  refill rate, tokens per second
-- ARGV[3]  tokens requested
-- Returns {allowed (1/0), retry_after_ms, remaining_tokens}
local capacity = tonumber(ARGV[1])
local rate = tonumber(ARGV[2])
local requested = tonumber(ARGV[3])

-- Use Redis server time so every app instance shares one clock.
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)

local state = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(state[1])
local ts = tonumber(state[2])
if tokens == nil then
  tokens = capacity
  ts = now
end

local elapsed = math.max(0, now - ts)
local clock_debt = math.max(0, ts - now)
tokens = math.min(capacity, tokens + elapsed * rate / 1000)

local allowed = 0
local retry_after = 0
if tokens >= requested then
  tokens = tokens - requested
  allowed = 1
else
  retry_after = math.min(9007199254740991, math.ceil((requested - tokens) * 1000 / rate) + clock_debt)
end

-- Preserve the high-water timestamp on a backwards clock jump. Otherwise
-- the same elapsed time would be credited again when the clock recovers.
redis.call('HSET', KEYS[1], 'tokens', tostring(tokens), 'ts', math.max(now, ts))
-- Do not let expiry reset the bucket before the clock catches up.
local ttl = math.min(9007199254740991, math.ceil(capacity * 1000 / rate) + 1000 + clock_debt)
redis.call('PEXPIRE', KEYS[1], string.format('%.0f', ttl))
return {allowed, retry_after, math.floor(tokens)}
