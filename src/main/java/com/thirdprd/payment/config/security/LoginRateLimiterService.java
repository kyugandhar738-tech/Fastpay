package com.thirdprd.payment.config.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Distributed login rate-limiter and brute-force lockout protection backed by Redis,
 * with graceful fallback to bounded local in-memory state when Redis is unavailable.
 */
@Service
public class LoginRateLimiterService {

    private static final Logger log = LoggerFactory.getLogger(LoginRateLimiterService.class);
    private static final String FAIL_KEY_PREFIX = "fastpay:auth:fail:";
    private static final String LOCK_KEY_PREFIX = "fastpay:auth:lockout:";
    private static final int MAX_LOCAL_ENTRIES = 10_000;

    private final StringRedisTemplate redisTemplate;
    private final int maxFailedAttempts;
    private final long lockoutDurationMs;

    private final Map<String, Integer> localFailedAttempts = new ConcurrentHashMap<>();
    private final Map<String, Long> localLockoutUntil = new ConcurrentHashMap<>();

    @Autowired
    public LoginRateLimiterService(
            @Autowired(required = false) StringRedisTemplate redisTemplate,
            @Value("${security.login.max-failed-attempts:5}") int maxFailedAttempts,
            @Value("${security.login.lockout-minutes:15}") long lockoutMinutes) {
        this.redisTemplate = redisTemplate;
        this.maxFailedAttempts = Math.max(1, maxFailedAttempts);
        this.lockoutDurationMs = Math.max(1, lockoutMinutes) * 60_000L;
    }

    public boolean isLockedOut(String normalizedEmail) {
        if (normalizedEmail == null || normalizedEmail.isBlank()) {
            return false;
        }
        if (redisTemplate != null) {
            try {
                Boolean locked = redisTemplate.hasKey(LOCK_KEY_PREFIX + normalizedEmail);
                if (Boolean.TRUE.equals(locked)) {
                    return true;
                }
            } catch (Exception ex) {
                log.debug("Redis unavailable during login lockout check; checking local fallback: {}", ex.getMessage());
            }
        }
        Long until = localLockoutUntil.get(normalizedEmail);
        if (until != null) {
            if (System.currentTimeMillis() < until) {
                return true;
            }
            localLockoutUntil.remove(normalizedEmail);
            localFailedAttempts.remove(normalizedEmail);
        }
        return false;
    }

    public void recordFailedAttempt(String normalizedEmail) {
        if (normalizedEmail == null || normalizedEmail.isBlank()) {
            return;
        }
        if (redisTemplate != null) {
            try {
                String failKey = FAIL_KEY_PREFIX + normalizedEmail;
                Long attempts = redisTemplate.opsForValue().increment(failKey);
                Duration lockoutDuration = Duration.ofMillis(lockoutDurationMs);
                if (attempts != null && attempts == 1L) {
                    redisTemplate.expire(failKey, lockoutDuration);
                }
                if (attempts != null && attempts >= maxFailedAttempts) {
                    redisTemplate.opsForValue().set(LOCK_KEY_PREFIX + normalizedEmail, "1", lockoutDuration);
                }
                return;
            } catch (Exception ex) {
                log.debug("Redis unavailable recording failed login; using local fallback: {}", ex.getMessage());
            }
        }
        evictExpiredLocalIfNeeded();
        int attempts = localFailedAttempts.getOrDefault(normalizedEmail, 0) + 1;
        localFailedAttempts.put(normalizedEmail, attempts);
        if (attempts >= maxFailedAttempts) {
            localLockoutUntil.put(normalizedEmail, System.currentTimeMillis() + lockoutDurationMs);
        }
    }

    public void reset(String normalizedEmail) {
        if (normalizedEmail == null || normalizedEmail.isBlank()) {
            return;
        }
        localFailedAttempts.remove(normalizedEmail);
        localLockoutUntil.remove(normalizedEmail);
        if (redisTemplate != null) {
            try {
                redisTemplate.delete(FAIL_KEY_PREFIX + normalizedEmail);
                redisTemplate.delete(LOCK_KEY_PREFIX + normalizedEmail);
            } catch (Exception ex) {
                log.debug("Redis unavailable clearing login rate-limit state: {}", ex.getMessage());
            }
        }
    }

    private void evictExpiredLocalIfNeeded() {
        if (localFailedAttempts.size() > MAX_LOCAL_ENTRIES) {
            long now = System.currentTimeMillis();
            localLockoutUntil.entrySet().removeIf(entry -> entry.getValue() < now);
            localFailedAttempts.keySet().retainAll(localLockoutUntil.keySet());
        }
    }
}
