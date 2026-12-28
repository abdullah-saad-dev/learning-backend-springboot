package com.example.demo.ratelimit;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

/**
 * Extracts the client IP address while resisting {@code X-Forwarded-For} spoofing.
 * <p>
 * Forwarded headers are consulted only when {@code trustPrivateProxies} is enabled
 * and {@code request.getRemoteAddr()} is a loopback or private proxy address. When
 * consulted, {@code X-Forwarded-For} is traversed right-to-left to select the
 * rightmost non-private hop (or the rightmost valid hop if all hops are private).
 * IP literals are strictly validated before parsing so hostnames never trigger DNS lookups.
 */
@Component
public class ClientIpResolver {

    private static final String HEADER_X_FORWARDED_FOR = "X-Forwarded-For";
    private static final String HEADER_X_REAL_IP = "X-Real-IP";
    private static final String UNKNOWN_IP = "unknown";

    private final RateLimitProperties properties;

    public ClientIpResolver(RateLimitProperties properties) {
        this.properties = properties;
    }

    public String resolve(HttpServletRequest request) {
        String remoteAddr = parseValidIp(request.getRemoteAddr());
        String normalizedRemote = remoteAddr != null ? remoteAddr : sanitizeFallback(request.getRemoteAddr());

        if (!Boolean.TRUE.equals(properties.trustPrivateProxies())) {
            return normalizedRemote;
        }
        if (remoteAddr == null || !isPrivateOrLoopback(remoteAddr)) {
            return normalizedRemote;
        }

        String xff = request.getHeader(HEADER_X_FORWARDED_FOR);
        if (xff != null && !xff.isBlank()) {
            String fromXff = resolveFromForwardedFor(xff);
            if (fromXff != null) {
                return fromXff;
            }
        }

        String xRealIp = parseValidIp(request.getHeader(HEADER_X_REAL_IP));
        if (xRealIp != null) {
            return xRealIp;
        }

        return normalizedRemote;
    }

    private String resolveFromForwardedFor(String headerValue) {
        String[] parts = headerValue.split(",");
        List<String> validIps = new ArrayList<>(parts.length);
        for (String part : parts) {
            String parsed = parseValidIp(part);
            if (parsed != null) {
                validIps.add(parsed);
            }
        }
        if (validIps.isEmpty()) {
            return null;
        }
        for (int i = validIps.size() - 1; i >= 0; i--) {
            String candidate = validIps.get(i);
            if (!isPrivateOrLoopback(candidate)) {
                return candidate;
            }
        }
        return validIps.get(validIps.size() - 1);
    }

    private String parseValidIp(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.startsWith("[") && value.endsWith("]") && value.length() > 2) {
            value = value.substring(1, value.length() - 1);
        }
        if (!isIpv4Literal(value) && !isIpv6LiteralSyntax(value)) {
            return null;
        }
        try {
            return InetAddress.getByName(value).getHostAddress();
        } catch (UnknownHostException ex) {
            return null;
        }
    }

    private boolean isPrivateOrLoopback(String normalizedIp) {
        try {
            InetAddress addr = InetAddress.getByName(normalizedIp);
            if (addr.isLoopbackAddress()
                    || addr.isSiteLocalAddress()
                    || addr.isLinkLocalAddress()
                    || addr.isAnyLocalAddress()) {
                return true;
            }
            byte[] bytes = addr.getAddress();
            // IPv6 Unique Local Addresses: fc00::/7
            return bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc;
        } catch (UnknownHostException ex) {
            return false;
        }
    }

    private static boolean isIpv4Literal(String value) {
        String[] octets = value.split("\\.", -1);
        if (octets.length != 4) {
            return false;
        }
        for (String octet : octets) {
            if (octet.isEmpty() || octet.length() > 3) {
                return false;
            }
            int parsed = 0;
            for (int i = 0; i < octet.length(); i++) {
                char c = octet.charAt(i);
                if (c < '0' || c > '9') {
                    return false;
                }
                parsed = (parsed * 10) + (c - '0');
            }
            if (parsed > 255) {
                return false;
            }
        }
        return true;
    }

    private static boolean isIpv6LiteralSyntax(String value) {
        if (value.length() > 45 || value.indexOf(':') < 0) {
            return false;
        }
        int colons = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean isHex = (c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F');
            if (c == ':') {
                colons++;
            } else if (!isHex && c != '.') {
                return false;
            }
        }
        return colons >= 2 && colons <= 7;
    }

    private static String sanitizeFallback(String raw) {
        if (raw == null || raw.isBlank()) {
            return UNKNOWN_IP;
        }
        return raw.trim();
    }
}
