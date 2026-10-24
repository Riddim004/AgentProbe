package com.agentprobe.agent;

import com.agentprobe.config.RuntimeProperties;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;

@Service
public class RunLeaseService {

    private static final String KEY_PREFIX = "agent:lease:";
    private static final DefaultRedisScript<Long> RENEW_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then "
                    + "return redis.call('pexpire', KEYS[1], ARGV[2]) else return 0 end",
            Long.class);
    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then "
                    + "return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;
    private final RuntimeProperties properties;

    public RunLeaseService(StringRedisTemplate redis, RuntimeProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    public boolean tryAcquire(String runId, String owner) {
        Boolean acquired = redis.opsForValue().setIfAbsent(key(runId), owner, leaseTtl());
        return Boolean.TRUE.equals(acquired);
    }

    public boolean renew(String runId, String owner) {
        Long result = redis.execute(RENEW_SCRIPT, List.of(key(runId)), owner,
                String.valueOf(leaseTtl().toMillis()));
        return result != null && result == 1L;
    }

    public void release(String runId, String owner) {
        redis.execute(RELEASE_SCRIPT, List.of(key(runId)), owner);
    }

    public boolean isLeased(String runId) {
        return Boolean.TRUE.equals(redis.hasKey(key(runId)));
    }

    public void forceExpire(String runId) {
        redis.delete(key(runId));
    }

    public Duration leaseTtl() {
        return properties.leaseTtl() == null ? Duration.ofSeconds(60) : properties.leaseTtl();
    }

    private String key(String runId) {
        return KEY_PREFIX + runId;
    }
}
