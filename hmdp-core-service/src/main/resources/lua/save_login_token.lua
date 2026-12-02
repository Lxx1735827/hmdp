-- KEYS[1] token key
-- ARGV[1] TTL 秒数
-- ARGV[2..] hash field/value 交替排列

local ttl = tonumber(ARGV[1])
if not ttl or ttl <= 0 then
    return 0
end

redis.call('DEL', KEYS[1])
for i = 2, #ARGV, 2 do
    redis.call('HSET', KEYS[1], ARGV[i], ARGV[i + 1])
end
redis.call('EXPIRE', KEYS[1], ttl)
return 1
