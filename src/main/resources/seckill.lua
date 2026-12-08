local stockKey = KEYS[1]
local orderKey = KEYS[2]
local voucherId = ARGV[1]
local userId = ARGV[2]
local orderId = ARGV[3]
local beginTime = tonumber(ARGV[4])   -- 单位秒(s)，来自数据库 begin_time 的时间戳
local endTime = tonumber(ARGV[5])     -- 单位秒(s)，来自数据库 end_time 的时间戳

-- 库存不足
if(tonumber(redis.call('get', stockKey)) <= 0) then
    return 1
end

-- 一人一单
if(redis.call('sismember', orderKey, userId) == 1) then
    return 2
end

-- 活动时间窗校验（用 Redis 服务器时间，避免客户端/服务器时钟偏差）
local now = tonumber(redis.call('time')[1])
--local now = redis.call('time')[1]
if(now < beginTime) then
    return 3     -- 活动未开始
end
if(now > endTime) then
    return 4     -- 活动已结束
end

redis.call('incrby', stockKey, -1)
redis.call('sadd', orderKey, userId)
redis.call('xadd','stream.orders','*','userId',userId,'voucherId',voucherId,'id',orderId)

return 0