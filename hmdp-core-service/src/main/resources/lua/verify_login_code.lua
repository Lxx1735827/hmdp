-- KEYS[1] 验证码
-- KEYS[2] 验证码错误次数
-- ARGV[1] 用户输入的验证码
-- ARGV[2] 最大尝试次数
-- ARGV[3] 错误次数有效期秒数

local code = redis.call('GET', KEYS[1])
if not code then
    return -1
end

local attempts = tonumber(redis.call('GET', KEYS[2]) or '0')
if attempts >= tonumber(ARGV[2]) then
    redis.call('DEL', KEYS[1])
    return -2
end

if code ~= ARGV[1] then
    attempts = redis.call('INCR', KEYS[2])
    if attempts == 1 then
        redis.call('EXPIRE', KEYS[2], ARGV[3])
    end
    if attempts >= tonumber(ARGV[2]) then
        redis.call('DEL', KEYS[1])
        return -2
    end
    return 0
end

redis.call('DEL', KEYS[1], KEYS[2])
return 1
