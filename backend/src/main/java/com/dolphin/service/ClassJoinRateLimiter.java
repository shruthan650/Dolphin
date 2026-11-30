package com.dolphin.service;

import com.dolphin.repository.ClassRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

/** Persistent, shared class-join throttling keyed on both authenticated student and source IP. */
@Service
public class ClassJoinRateLimiter {

    private final ClassRepository classRepository;
    private final Clock clock;
    private final byte[] key;
    private final Duration window;
    private final int userLimit;
    private final int ipLimit;

    public ClassJoinRateLimiter(
            ClassRepository classRepository,
            Clock clock,
            @Value("${jwt.secret}") String secret,
            @Value("${class.join.rate-limit.window:15m}") Duration window,
            @Value("${class.join.rate-limit.user-max-attempts:10}") int userLimit,
            @Value("${class.join.rate-limit.ip-max-attempts:120}") int ipLimit) {
        if (window.isZero() || window.isNegative() || window.toSeconds() < 1
                || userLimit < 1 || ipLimit < 1) {
            throw new IllegalArgumentException("Class-join rate-limit configuration must use positive values");
        }
        this.classRepository = classRepository;
        this.clock = clock;
        this.key = secret.getBytes(StandardCharsets.UTF_8);
        this.window = window;
        this.userLimit = userLimit;
        this.ipLimit = ipLimit;
    }

    public boolean allow(String studentId, String remoteAddress) {
        Instant now = clock.instant();
        Instant windowStart = windowStart(now);
        Instant expiredBefore = now.minus(window);
        String userHash = hash("join-user:" + studentId);
        String ipHash = hash("join-ip:" + safeAddress(remoteAddress));
        boolean withinUserLimit = classRepository.recordClassJoinAttempt(userHash, windowStart, expiredBefore, userLimit);
        boolean withinIpLimit = classRepository.recordClassJoinAttempt(ipHash, windowStart, expiredBefore, ipLimit);
        return withinUserLimit && withinIpLimit;
    }

    private Instant windowStart(Instant now) {
        long windowSeconds = window.toSeconds();
        return Instant.ofEpochSecond(Math.floorDiv(now.getEpochSecond(), windowSeconds) * windowSeconds);
    }

    private static String safeAddress(String address) {
        return address == null || address.isBlank() ? "unknown" : address;
    }

    private String hash(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Unable to initialize class-join rate limiting", ex);
        }
    }
}
