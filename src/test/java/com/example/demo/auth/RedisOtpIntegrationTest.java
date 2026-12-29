package com.example.demo.auth;

import com.example.demo.MockMvcSecurity;
import com.example.demo.PostgresTestContainer;
import com.example.demo.auth.entity.User;
import com.example.demo.auth.enums.Role;
import com.example.demo.auth.otp.OtpMetrics;
import com.example.demo.auth.otp.port.OtpRecord;
import com.example.demo.auth.otp.port.OtpStore;
import com.example.demo.auth.repository.UserRepository;
import com.example.demo.auth.service.MailVerificationService;
import com.jayway.jsonpath.JsonPath;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import({PostgresTestContainer.class, MockMvcSecurity.class})
class RedisOtpIntegrationTest {

    private static final String PASSWORD = "correct-horse-battery-staple-1!";
    private static final String KEY_PREFIX = "managable:auth:otp:";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private OtpStore otpStore;
    @Autowired
    private MailVerificationService mailVerificationService;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private MeterRegistry meterRegistry;
    @Autowired
    private OtpMetrics otpMetrics;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    @Qualifier("otpRedisCircuitBreaker")
    private CircuitBreaker otpRedisCircuitBreaker;

    @BeforeEach
    void setUp() {
        otpRedisCircuitBreaker.reset();
        clearOtpKeys();
        jdbc.execute("truncate table users cascade");
    }

    @AfterEach
    void tearDown() {
        otpRedisCircuitBreaker.reset();
        clearOtpKeys();
    }

    @Test
    void otpStoredInRedisWithNativeTtlCaseInsensitivelyAndConsumedOnSignup() throws Exception {
        String mixedEmail = "CaseMix@Example.com";
        String normalizedEmail = "casemix@example.com";
        String key = KEY_PREFIX + normalizedEmail;

        String otp = mailVerificationService.sendOtp(mixedEmail);

        String storedJson = redisTemplate.opsForValue().get(key);
        assertThat(storedJson).isNotNull().doesNotContain(otp);
        Long ttlSeconds = redisTemplate.getExpire(key, TimeUnit.SECONDS);
        assertThat(ttlSeconds).isNotNull().isGreaterThan(0L).isLessThanOrEqualTo(300L);

        mvc.perform(post("/auth/otp/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","otp":"%s"}""".formatted(normalizedEmail, otp)))
                .andExpect(status().isOk());

        mvc.perform(post("/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"casemix","email":"%s","password":"%s","otp":"%s"}"""
                                .formatted(normalizedEmail, PASSWORD, otp)))
                .andExpect(status().isOk());

        assertThat(redisTemplate.hasKey(key)).isFalse();
    }

    @Test
    void fiveWrongGuessesInvalidateAndDeleteOtpFromRedis() throws Exception {
        String email = "lockout@example.com";
        String key = KEY_PREFIX + email;
        String realOtp = mailVerificationService.sendOtp(email);
        String wrongOtp = realOtp.equals("000000") ? "999999" : "000000";

        double lockoutsBefore = meterRegistry.get("auth.otp.lockouts").counter().count();

        for (int attempt = 1; attempt <= 4; attempt++) {
            mvc.perform(post("/auth/otp/verify")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"email":"%s","otp":"%s"}""".formatted(email, wrongOtp)))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

            OtpRecord afterMiss = otpStore.findByEmail(email).orElseThrow();
            assertThat(afterMiss.failedAttempts()).isEqualTo(attempt);
        }

        // 5th wrong guess invalidates and deletes the OTP
        mvc.perform(post("/auth/otp/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","otp":"%s"}""".formatted(email, wrongOtp)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Too many failed attempts. Please request a new verification code."));

        assertThat(redisTemplate.hasKey(key)).isFalse();
        assertThat(meterRegistry.get("auth.otp.lockouts").counter().count()).isEqualTo(lockoutsBefore + 1.0);

        // Even the real OTP is now rejected
        mvc.perform(post("/auth/otp/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","otp":"%s"}""".formatted(email, realOtp)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void smtpFailureCompensatesByDeletingUnsentOtpFromRedis() {
        String email = "smtpfail@example.com";
        JavaMailSender failingSender = new JavaMailSenderImpl() {
            @Override
            public void send(SimpleMailMessage simpleMessage) {
                throw new IllegalStateException("SMTP down");
            }
        };
        MailVerificationService service = new MailVerificationService(
                otpStore,
                userRepository,
                failingSender,
                Clock.systemUTC(),
                otpMetrics,
                Duration.ofMinutes(5),
                5,
                "no-reply@managable.local"
        );

        double failuresBefore = meterRegistry.get("auth.otp.send.failures").counter().count();

        assertThatThrownBy(() -> service.sendOtp(email))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("SMTP down");

        assertThat(meterRegistry.get("auth.otp.send.failures").counter().count()).isEqualTo(failuresBefore + 1.0);
        assertThat(otpStore.findByEmail(email)).isEmpty();
    }

    @Test
    void openCircuitBreakerReturns503ForOtpWhileLoginAndApiStayUp() throws Exception {
        userRepository.saveAndFlush(User.builder()
                .username("survivor")
                .email("survivor@example.com")
                .password(passwordEncoder.encode(PASSWORD))
                .enabled(true)
                .role(Role.USER)
                .build());

        otpRedisCircuitBreaker.transitionToOpenState();

        mvc.perform(post("/auth/otp/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"new@example.com\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Verification unavailable"));

        mvc.perform(post("/auth/otp/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"new@example.com\",\"otp\":\"123456\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        // Login and protected API continue working normally
        String loginBody = mvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"survivor@example.com","password":"%s"}""".formatted(PASSWORD)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String token = JsonPath.read(loginBody, "$.accessToken");

        mvc.perform(get("/api/tasks").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk());
    }

    private void clearOtpKeys() {
        Set<String> keys = redisTemplate.keys(KEY_PREFIX + "*");
        if (keys != null && !keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
    }
}
