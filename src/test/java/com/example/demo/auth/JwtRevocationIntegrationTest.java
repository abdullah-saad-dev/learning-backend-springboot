package com.example.demo.auth;

import com.example.demo.MockMvcSecurity;
import com.example.demo.PostgresTestContainer;
import com.example.demo.auth.entity.User;
import com.example.demo.auth.enums.Role;
import com.example.demo.auth.repository.UserRepository;
import com.jayway.jsonpath.JsonPath;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import({PostgresTestContainer.class, MockMvcSecurity.class})
class JwtRevocationIntegrationTest {

    private static final String EMAIL = "revocation@example.com";
    private static final String PASSWORD = "correct-horse-battery-staple";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private UserRepository users;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MeterRegistry meterRegistry;
    @Autowired
    @Qualifier("authRevocationCircuitBreaker")
    private CircuitBreaker authRevocationCircuitBreaker;

    @BeforeEach
    void setUp() {
        authRevocationCircuitBreaker.reset();
        jdbc.execute("truncate table users cascade");
        users.save(User.builder()
                .username("bob")
                .email(EMAIL)
                .password(passwordEncoder.encode(PASSWORD))
                .enabled(true)
                .role(Role.USER)
                .build());
    }

    @AfterEach
    void tearDown() {
        authRevocationCircuitBreaker.reset();
    }

    @Test
    void singleDeviceLogoutRevokesOnlyThatDevicesAccessTokenAndIsIdempotent() throws Exception {
        Session laptop = login();
        Session phone = login();

        mvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + laptop.accessToken()))
                .andExpect(status().isOk());
        mvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + phone.accessToken()))
                .andExpect(status().isOk());

        mvc.perform(post("/auth/logout")
                        .cookie(new Cookie("refreshToken", laptop.refreshToken()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + laptop.accessToken()))
                .andExpect(status().isNoContent());

        // Laptop JWT rejected immediately; Phone JWT remains valid
        mvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + laptop.accessToken()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + phone.accessToken()))
                .andExpect(status().isOk());

        // Repeating logout with already-revoked Bearer token still returns 204 idempotently
        mvc.perform(post("/auth/logout")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + laptop.accessToken()))
                .andExpect(status().isNoContent());
    }

    @Test
    void logoutAllRevokesEveryDeviceImmediatelyWhileFreshLoginWorks() throws Exception {
        Session laptop = login();
        Session phone = login();

        mvc.perform(post("/auth/logout-all")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + laptop.accessToken()))
                .andExpect(status().isNoContent());

        mvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + laptop.accessToken()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + phone.accessToken()))
                .andExpect(status().isUnauthorized());

        // Re-login immediately after logout-all issues a token with a newer iat_ms and works
        Thread.sleep(5);
        Session fresh = login();
        mvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + fresh.accessToken()))
                .andExpect(status().isOk());
    }

    @Test
    void refreshTokenReuseDetectionAlsoRevokesActiveAccessTokens() throws Exception {
        Session session = login();

        // Rotate once to obtain a ROTATED refresh token
        mvc.perform(post("/auth/refresh").cookie(new Cookie("refreshToken", session.refreshToken())))
                .andExpect(status().isOk());

        // Push rotated_at past the 30s grace window so replay triggers reuse detection
        jdbc.update("update refresh_tokens set rotated_at = now() - interval '60 seconds' where status = 'ROTATED'");

        mvc.perform(post("/auth/refresh").cookie(new Cookie("refreshToken", session.refreshToken())))
                .andExpect(status().isUnauthorized());

        // Previously valid access JWT is now immediately rejected
        mvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + session.accessToken()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void openCircuitBreakerFailsOpenToAllowValidJwtAndCountsMetric() throws Exception {
        Session session = login();

        mvc.perform(post("/auth/logout")
                        .cookie(new Cookie("refreshToken", session.refreshToken()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + session.accessToken()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + session.accessToken()))
                .andExpect(status().isUnauthorized());

        double failOpenBefore = meterRegistry.get("auth.revocation.fail_open").counter().count();
        authRevocationCircuitBreaker.transitionToOpenState();

        mvc.perform(get("/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + session.accessToken()))
                .andExpect(status().isOk());
        assertThat(meterRegistry.get("auth.revocation.fail_open").counter().count())
                .isEqualTo(failOpenBefore + 1.0);
    }

    private Session login() throws Exception {
        MvcResult result = mvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + EMAIL + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String accessToken = JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken");
        String setCookie = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(setCookie).isNotNull();
        String refreshToken = setCookie.split(";", 2)[0].split("=", 2)[1];
        return new Session(accessToken, refreshToken);
    }

    private record Session(String accessToken, String refreshToken) {
    }
}
