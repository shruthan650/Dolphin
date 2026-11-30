package com.dolphin;

import com.dolphin.model.User;
import com.dolphin.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class LoginLockoutIntegrationTest extends IntegrationTestSupport {

    private static final String WRONG = "WrongPassword1";
    private static final String GENERIC = "Invalid email or password";
    private static final int LOCKOUT_THRESHOLD = 5;
    private static final int ACCOUNT_IP_LIMIT = 8;

    @Autowired
    private MutableClock clock;

    @Autowired
    private UserRepository userRepository;

    private ResultActions attempt(String email, String password) throws Exception {
        return attemptFrom(email, password, "test-" + email);
    }

    private ResultActions attemptFrom(String email, String password, String remoteAddress) throws Exception {
        MockHttpServletRequestBuilder request = withJson(post("/api/auth/login"),
                Map.of("email", email, "password", password));
        return mvc.perform(request.with(mockRequest -> {
            mockRequest.setRemoteAddr(remoteAddress);
            return mockRequest;
        }));
    }

    @Test
    void failedLoginsIncrementCounterAndLockAccountAcrossAddresses() throws Exception {
        String email = registerStudent().email();
        for (int i = 1; i < LOCKOUT_THRESHOLD; i++) {
            attemptFrom(email, WRONG, "ip-1").andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.message").value(GENERIC));
            User user = userRepository.findByEmail(email).orElseThrow();
            assertThat(user.getFailedLoginAttempts()).isEqualTo(i);
            assertThat(user.getLockedUntil()).isNull();
        }

        // Reaching threshold locks the account.
        attemptFrom(email, WRONG, "ip-1").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value(GENERIC));
        User locked = userRepository.findByEmail(email).orElseThrow();
        assertThat(locked.getFailedLoginAttempts()).isEqualTo(LOCKOUT_THRESHOLD);
        assertThat(locked.getLockedUntil()).isAfter(clock.instant());

        // Even with the correct password from a different IP, the locked account is rejected generically.
        attemptFrom(email, PASSWORD, "ip-2").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value(GENERIC));
    }

    @Test
    void expiredLockoutAllowsAuthenticationAndResetsState() throws Exception {
        String email = registerStudent().email();
        for (int i = 0; i < LOCKOUT_THRESHOLD; i++) {
            attemptFrom(email, WRONG, "ip-1").andExpect(status().isUnauthorized());
        }
        attemptFrom(email, PASSWORD, "ip-2").andExpect(status().isUnauthorized());

        clock.advance(Duration.ofMinutes(15));

        attemptFrom(email, PASSWORD, "ip-2").andExpect(status().isOk());
        User unlocked = userRepository.findByEmail(email).orElseThrow();
        assertThat(unlocked.getFailedLoginAttempts()).isZero();
        assertThat(unlocked.getLockedUntil()).isNull();
    }

    @Test
    void wrongPasswordAfterExpiredLockoutRestartsCountAtOne() throws Exception {
        String email = registerStudent().email();
        for (int i = 0; i < LOCKOUT_THRESHOLD; i++) {
            attemptFrom(email, WRONG, "ip-1").andExpect(status().isUnauthorized());
        }
        clock.advance(Duration.ofMinutes(15));

        attemptFrom(email, WRONG, "ip-2").andExpect(status().isUnauthorized());
        User user = userRepository.findByEmail(email).orElseThrow();
        assertThat(user.getFailedLoginAttempts()).isEqualTo(1);
        assertThat(user.getLockedUntil()).isNull();

        // Correct password still works since it has not reached threshold again.
        attemptFrom(email, PASSWORD, "ip-2").andExpect(status().isOk());
    }

    @Test
    void successfulLoginResetsFailedAttemptsAndAccountIpBucket() throws Exception {
        String email = registerStudent().email();
        for (int i = 0; i < 2; i++) {
            attempt(email, WRONG).andExpect(status().isUnauthorized());
        }
        attempt(email, PASSWORD).andExpect(status().isOk());
        User user = userRepository.findByEmail(email).orElseThrow();
        assertThat(user.getFailedLoginAttempts()).isZero();
        assertThat(user.getLockedUntil()).isNull();

        // Account/IP bucket was also reset, so we get a fresh window for an unknown or different attempt.
        String unknown = uniqueEmail("fresh");
        for (int i = 0; i < ACCOUNT_IP_LIMIT; i++) {
            attempt(unknown, WRONG).andExpect(status().isUnauthorized());
        }
        attempt(unknown, WRONG).andExpect(status().isTooManyRequests());
    }

    @Test
    void unknownEmailReceivesGenericFailuresAndIsAlsoThrottled() throws Exception {
        String email = uniqueEmail("nobody");
        for (int i = 0; i < ACCOUNT_IP_LIMIT; i++) {
            attempt(email, WRONG).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.message").value(GENERIC));
        }
        attempt(email, WRONG).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.message").value(GENERIC));
    }

    @Test
    void invalidRequestsDoNotCountAsAttempts() throws Exception {
        String email = registerStudent().email();
        attempt(email, WRONG).andExpect(status().isUnauthorized());
        attempt(email, WRONG).andExpect(status().isUnauthorized());
        mvc.perform(withJson(post("/api/auth/login"), Map.of("email", email)))
                .andExpect(status().isBadRequest());
        attempt(email, PASSWORD).andExpect(status().isOk());
    }

    @Test
    void concurrentFailedAttemptsDoNotBypassLockoutThreshold() throws Exception {
        String email = registerStudent().email();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                final int idx = i;
                tasks.add(() -> attemptFrom(email, WRONG, "concurrent-ip-" + idx).andReturn().getResponse().getStatus());
            }
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> future : pool.invokeAll(tasks)) {
                statuses.add(future.get());
            }
            assertThat(statuses).allMatch(s -> s == 401);
            User user = userRepository.findByEmail(email).orElseThrow();
            assertThat(user.getFailedLoginAttempts()).isEqualTo(LOCKOUT_THRESHOLD);
            assertThat(user.getLockedUntil()).isAfter(clock.instant());
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void concurrentRequestsCannotExceedTheAccountAddressLimit() throws Exception {
        String email = uniqueEmail("concurrent-unknown");
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                tasks.add(() -> attempt(email, WRONG).andReturn().getResponse().getStatus());
            }
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> future : pool.invokeAll(tasks)) {
                statuses.add(future.get());
            }
            assertThat(statuses.stream().filter(status -> status == 401).count()).isEqualTo(ACCOUNT_IP_LIMIT);
            assertThat(statuses.stream().filter(status -> status == 429).count()).isEqualTo(4);
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void rateLimitWindowExpires() throws Exception {
        String email = uniqueEmail("window-unknown");
        for (int i = 0; i < ACCOUNT_IP_LIMIT; i++) {
            attempt(email, WRONG).andExpect(status().isUnauthorized());
        }
        attempt(email, WRONG).andExpect(status().isTooManyRequests());
        clock.advance(Duration.ofMinutes(15));
        attempt(email, WRONG).andExpect(status().isUnauthorized());
    }

    @Test
    void spoofedForwardedHeadersCannotBypassLoginRateLimit() throws Exception {
        String email = uniqueEmail("spoof-login");
        for (int i = 0; i < ACCOUNT_IP_LIMIT; i++) {
            mvc.perform(withJson(post("/api/auth/login"), Map.of("email", email, "password", WRONG))
                            .header("X-Forwarded-For", "198.51.100." + i)
                            .header("Forwarded", "for=198.51.100." + i)
                            .with(request -> {
                                request.setRemoteAddr("direct-client-ip");
                                return request;
                            }))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(withJson(post("/api/auth/login"), Map.of("email", email, "password", WRONG))
                        .header("X-Forwarded-For", "203.0.113.99")
                        .header("Forwarded", "for=203.0.113.99")
                        .with(request -> {
                            request.setRemoteAddr("direct-client-ip");
                            return request;
                        }))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void missingClientIpStillEnforcesRateLimit() throws Exception {
        String email = uniqueEmail("missing-ip");
        for (int i = 0; i < ACCOUNT_IP_LIMIT; i++) {
            attemptFrom(email, WRONG, "").andExpect(status().isUnauthorized());
        }
        attemptFrom(email, WRONG, "").andExpect(status().isTooManyRequests());
    }
}
