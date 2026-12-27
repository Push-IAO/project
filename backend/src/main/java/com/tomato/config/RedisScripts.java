package com.tomato.config;

/**
 * Server-side atomic Lua scripts executed in 1 network round trip to eliminate TOCTOU races.
 */
public final class RedisScripts {

    /**
     * Atomically records a rider ping in GEO, HASH metadata, heartbeat ZSET, and dirty sync SET.
     * KEYS: [1]=riders:geo, [2]=riders:heartbeat, [3]=rider:meta:{id}, [4]=riders:dirty
     * ARGV: [1]=riderId, [2]=lng, [3]=lat, [4]=nowMs, [5]=heading, [6]=speedKmh, [7]=metaTtlSec, [8]=defaultCapacity (or "-1" for 1-RTT fast path)
     * Returns: current active_orders count, or -1 if capacity is not yet initialized in Redis (cold miss)
     */
    public static final String PING_LOCATION = """
            local cap = redis.call('HGET', KEYS[3], 'capacity')
            if not cap then
                if ARGV[8] == '-1' then
                    return -1
                end
                redis.call('HSET', KEYS[3], 'capacity', ARGV[8], 'active_orders', '0')
            end
            redis.call('GEOADD', KEYS[1], ARGV[2], ARGV[3], ARGV[1])
            redis.call('ZADD', KEYS[2], ARGV[4], ARGV[1])
            redis.call('SADD', KEYS[4], ARGV[1])
            redis.call('HSET', KEYS[3],
                'lat', ARGV[3],
                'lng', ARGV[2],
                'last_seen_ms', ARGV[4],
                'heading', ARGV[5],
                'speed_kmh', ARGV[6],
                'online', '1')
            redis.call('EXPIRE', KEYS[3], ARGV[7])
            return tonumber(redis.call('HGET', KEYS[3], 'active_orders') or '0')
            """;

    /**
     * Checks that an order is not yet assigned and a rider is online, fresh, and below capacity
     * (including unexpired pending offers) before placing an offer reservation.
     * KEYS: [1]=dispatch:assigned:{orderId}, [2]=rider:meta:{riderId}, [3]=dispatch:tried:{orderId}, [4]=dispatch:offer_deadlines, [5]=dispatch:offer:{offerId}, [6]=rider:pending_offers:{riderId}
     * ARGV: [1]=riderId, [2]=nowMs, [3]=cutoffMs, [4]=expiresAtMs, [5]=deadlineMember, [6]=offerTtlSec, [7]=triedTtlSec, [8]=offerId
     * Returns: 1 if reserved, 0 if ineligible
     */
    public static final String RESERVE_RIDER_OFFER = """
            if redis.call('EXISTS', KEYS[1]) == 1 then
                return 0
            end
            if redis.call('SISMEMBER', KEYS[3], ARGV[1]) == 1 then
                return 0
            end
            local online = redis.call('HGET', KEYS[2], 'online')
            local lastSeen = tonumber(redis.call('HGET', KEYS[2], 'last_seen_ms') or '0')
            local active = tonumber(redis.call('HGET', KEYS[2], 'active_orders') or '0')
            local cap = tonumber(redis.call('HGET', KEYS[2], 'capacity') or '0')
            local pending = tonumber(redis.call('SCARD', KEYS[6]) or '0')
            if online ~= '1' or lastSeen < tonumber(ARGV[3]) or cap <= 0 or (active + pending) >= cap then
                return 0
            end
            redis.call('SADD', KEYS[3], ARGV[1])
            redis.call('EXPIRE', KEYS[3], ARGV[7])
            redis.call('ZADD', KEYS[4], ARGV[4], ARGV[5])
            redis.call('SET', KEYS[5], ARGV[1], 'EX', ARGV[6])
            redis.call('SADD', KEYS[6], ARGV[8])
            redis.call('EXPIRE', KEYS[6], ARGV[7])
            return 1
            """;

    /**
     * Syncs Redis after Postgres atomically accepts an offer.
     * KEYS: [1]=dispatch:assigned:{orderId}, [2]=rider:meta:{riderId}, [3]=dispatch:offer_deadlines, [4]=dispatch:offer:{offerId}, [5]=rider:active_orders:{riderId}
     * ARGV: [1]=riderId, [2]=deadlineMember, [3]=orderId, [4]=assignedTtlSec
     */
    public static final String COMMIT_OFFER_ACCEPT = """
            redis.call('SET', KEYS[1], ARGV[1], 'EX', ARGV[4])
            redis.call('HINCRBY', KEYS[2], 'active_orders', 1)
            redis.call('ZREM', KEYS[3], ARGV[2])
            redis.call('DEL', KEYS[4])
            redis.call('SADD', KEYS[5], ARGV[3])
            redis.call('EXPIRE', KEYS[5], ARGV[4])
            return 1
            """;

    /**
     * Releases a rider capacity slot on order delivery or cancellation after assignment.
     * KEYS: [1]=rider:meta:{riderId}, [2]=rider:active_orders:{riderId}, [3]=rider:active_coords:{riderId}
     * ARGV: [1]=orderId
     */
    public static final String RELEASE_RIDER_SLOT = """
            local removed = redis.call('SREM', KEYS[2], ARGV[1])
            redis.call('HDEL', KEYS[3], ARGV[1])
            local current = tonumber(redis.call('HGET', KEYS[1], 'active_orders') or '0')
            if removed == 1 and current > 0 then
                redis.call('HINCRBY', KEYS[1], 'active_orders', -1)
            end
            return tonumber(redis.call('HGET', KEYS[1], 'active_orders') or '0')
            """;

    /**
     * Evicts a rider only if their heartbeat is still at or below cutoffMs (prevents racing with a fresh ping).
     * KEYS: [1]=riders:geo, [2]=riders:heartbeat, [3]=rider:meta:{riderId}
     * ARGV: [1]=riderId, [2]=cutoffMs
     * Returns: 1 if evicted, 0 if rider sent a newer ping
     */
    public static final String EVICT_OFFLINE_RIDER = """
            local score = tonumber(redis.call('ZSCORE', KEYS[2], ARGV[1]) or '-1')
            if score == -1 or score > tonumber(ARGV[2]) then
                return 0
            end
            redis.call('ZREM', KEYS[1], ARGV[1])
            redis.call('ZREM', KEYS[2], ARGV[1])
            redis.call('HSET', KEYS[3], 'online', '0')
            local active = tonumber(redis.call('HGET', KEYS[3], 'active_orders') or '0')
            if active <= 0 then
                redis.call('EXPIRE', KEYS[3], 300)
            end
            return 1
            """;

    /**
     * Atomic fixed-window rate limiter in 1 RTT.
     * KEYS: [1]=rl:{bucket}:{subject}
     * ARGV: [1]=windowSeconds
     * Returns: {currentCount, remainingTtlSeconds}
     */
    public static final String RATE_LIMIT_CHECK = """
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then
                redis.call('EXPIRE', KEYS[1], ARGV[1])
            end
            local ttl = redis.call('TTL', KEYS[1])
            if ttl < 0 then
                redis.call('EXPIRE', KEYS[1], ARGV[1])
                ttl = tonumber(ARGV[1])
            end
            return {count, ttl}
            """;

    /**
     * Seeds rider metadata hashes in 1 RTT per chunk without flooding the Redis connection pool.
     * KEYS: [1..N]=rider:meta:{id}
     * ARGV: [1]=ttlSeconds, [2..N+1]=capacity for each rider
     * Returns: number of riders seeded
     */
    public static final String SEED_RIDER_META_BATCH = """
            local ttl = tonumber(ARGV[1])
            for i = 1, #KEYS do
                redis.call('HSET', KEYS[i], 'capacity', ARGV[i + 1], 'active_orders', '0', 'online', '0')
                redis.call('EXPIRE', KEYS[i], ttl)
            end
            return #KEYS
            """;

    /**
     * Fetches multiple rider metadata hashes in 1 RTT using a single Redis connection.
     * KEYS: [1..N]=rider:meta:{id}
     * Returns: array of HGETALL flat key/value arrays matching KEYS order
     */
    public static final String BATCH_HGETALL = """
            local out = {}
            for i = 1, #KEYS do
                out[i] = redis.call('HGETALL', KEYS[i])
            end
            return out
            """;

    private RedisScripts() {
    }
}
