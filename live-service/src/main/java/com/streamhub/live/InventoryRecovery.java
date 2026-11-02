package com.streamhub.live;

import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.transaction.annotation.Transactional;

/** Activity DB row serializes rebuilds with DB reservations; epochs fence pre-rebuild Lua reservations. */
@Service
public class InventoryRecovery {
    private final ActivityRepository activities;
    private final ActivityOrderRepository orders;
    private final StringRedisTemplate redis;
    private static final RedisScript<Long> REBUILD = RedisScript.of("""
        redis.call('INCR', KEYS[4])
        redis.call('SET', KEYS[1], ARGV[1])
        redis.call('DEL', KEYS[2], KEYS[5])
        for i = 2, #ARGV do redis.call('SADD', KEYS[2], ARGV[i]) end
        redis.call('DEL', KEYS[3])
        return 1
        """, Long.class);
    public InventoryRecovery(ActivityRepository activities, ActivityOrderRepository orders, StringRedisTemplate redis) {
        this.activities = activities; this.orders = orders; this.redis = redis;
    }
    @Transactional
    public void rebuild(long id) {
        activities.lock(id);
        Activity activity = activities.findById(id).orElseThrow();
        if (!"ACTIVE".equals(activity.status())) return;
        String prefix = "activity:{" + id + "}:";
        redis.opsForValue().set(prefix + "recovering", "1", java.time.Duration.ofSeconds(60));
        List<Long> users = orders.findReservedUserIds(id);
        if (users.size() > activity.stock()) throw new IllegalStateException("Oversold activity: " + id);
        List<String> args = new ArrayList<>(); args.add("" + (activity.stock()-users.size()));
        for (long user : users) args.add("" + user);
        redis.execute(REBUILD, List.of(prefix+"stock", prefix+"users", prefix+"recovering", prefix+"epoch", prefix+"reservations"), args.toArray());
    }
}
