package com.example.demo.ratelimit;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class ClientIpResolverTest {

    private final ClientIpResolver trustingResolver = new ClientIpResolver(
            new RateLimitProperties(
                    true,
                    true,
                    new RateLimitProperties.Tier(10, 10, Duration.ofMinutes(1)),
                    new RateLimitProperties.Tier(60, 10, Duration.ofSeconds(1))
            )
    );

    private final ClientIpResolver strictResolver = new ClientIpResolver(
            new RateLimitProperties(
                    true,
                    false,
                    new RateLimitProperties.Tier(10, 10, Duration.ofMinutes(1)),
                    new RateLimitProperties.Tier(60, 10, Duration.ofSeconds(1))
            )
    );

    @Test
    void directPublicRemoteAddrIgnoresSpoofedForwardedHeaders() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("198.51.100.7");
        request.addHeader("X-Forwarded-For", "1.1.1.1");
        request.addHeader("X-Real-IP", "2.2.2.2");

        assertThat(trustingResolver.resolve(request)).isEqualTo("198.51.100.7");
    }

    @Test
    void privateProxyPicksRightmostNonPrivateHopDefeatingLeftmostSpoof() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("172.18.0.5");
        request.addHeader("X-Forwarded-For", "1.1.1.1, 203.0.113.9");

        assertThat(trustingResolver.resolve(request)).isEqualTo("203.0.113.9");
    }

    @Test
    void multiProxyChainSkipsTrailingPrivateHopsAndPicksRightmostPublicClient() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("10.0.0.1");
        request.addHeader("X-Forwarded-For", "1.1.1.1, 203.0.113.9, 10.0.0.5");

        assertThat(trustingResolver.resolve(request)).isEqualTo("203.0.113.9");
    }

    @Test
    void allPrivateDockerChainReturnsRightmostValidHop() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("172.18.0.2");
        request.addHeader("X-Forwarded-For", "10.0.0.99, 172.18.0.1");

        assertThat(trustingResolver.resolve(request)).isEqualTo("172.18.0.1");
    }

    @Test
    void fallsBackToXRealIpWhenForwardedForIsMissingOrInvalid() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Forwarded-For", "not-an-ip, attacker.example.com");
        request.addHeader("X-Real-IP", "203.0.113.42");

        assertThat(trustingResolver.resolve(request)).isEqualTo("203.0.113.42");
    }

    @Test
    void ipv6LoopbackTrustsProxyAndInvalidHostnameIsIgnored() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("::1");
        request.addHeader("X-Forwarded-For", "spoofed.invalid.host");

        assertThat(trustingResolver.resolve(request)).isEqualTo("0:0:0:0:0:0:0:1");
    }

    @Test
    void trustPrivateProxiesFalseAlwaysUsesRemoteAddr() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Forwarded-For", "203.0.113.10");
        request.addHeader("X-Real-IP", "203.0.113.11");

        assertThat(strictResolver.resolve(request)).isEqualTo("127.0.0.1");
    }
}
