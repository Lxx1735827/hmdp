-- KEYS[1] 验证码冷却
-- KEYS[2] 手机号小时发送计数
-- KEYS[3] IP小时发送计数
-- KEYS[4] 验证码
-- KEYS[5] 验证码错误次数
-- ARGV[1] 冷却秒数
-- ARGV[2] 手机号小时上限
-- ARGV[3] IP小时上限
-- ARGV[4] 小时窗口秒数
-- ARGV[5] 验证码
-- ARGV[6] 验证码有效期秒数

if redis.call('EXISTS', KEYS[1]) == 1 then
    return 0
end

local phoneCount = tonumber(redis.call('GET', KEYS[2]) or '0')
if phoneCount >= tonumber(ARGV[2]) then
    return -1
end

local ipCount = tonumber(redis.call('GET', KEYS[3]) or '0')
if ipCount >= tonumber(ARGV[3]) then
    return -2
end

redis.call('SET', KEYS[1], '1', 'EX', ARGV[1])

local newPhoneCount = redis.call('INCR', KEYS[2])
if newPhoneCount == 1 then
    redis.call('EXPIRE', KEYS[2], ARGV[4])
end

local newIpCount = redis.call('INCR', KEYS[3])
if newIpCount == 1 then
    redis.call('EXPIRE', KEYS[3], ARGV[4])
end

redis.call('DEL', KEYS[5])
redis.call('SET', KEYS[4], ARGV[5], 'EX', ARGV[6])
return 1
