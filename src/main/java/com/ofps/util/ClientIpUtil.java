package com.ofps.util;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.regex.Pattern;

/**
 * The address a request really came from, for the sign-in throttle ({@code LoginRateLimiter}: 5 failures / 15 minutes per IP and
 * username), the two-factor and password-reset limits, and audit rows.
 *
 * <p><b>Why this is careful.</b> Every header here is written by the caller unless one of OUR proxies overwrote it. This class used to
 * believe {@code CF-Connecting-IP} first, from anyone (nginx passes it through), then fall back to {@code X-Real-IP} and the connection's
 * address: so a caller who sent {@code CF-Connecting-IP: <any address>} chose which throttle bucket they were counted in, and a
 * different address on every attempt meant no bucket ever filled - unlimited password guesses against any account, the
 * administrator's included. A caller reaching the backend directly, without nginx, could do the same through
 * {@code X-Forwarded-For} (see the paragraph on Spring's filter below).
 *
 * <p><b>The rule now</b> (the one Tomcat's RemoteIpValve applies, which is what Spring Boot's "native" forwarded-headers mode uses):
 * <ol>
 *   <li>A connection that did not come from one of our own proxies is counted under the address of the connection itself; its
 *       headers are ignored. Our own proxies are addresses on a private network (loopback, 10/8, 172.16/12, 192.168/16, link-local,
 *       100.64/10, IPv6 unique-local) and anything listed in {@code TRUSTED_PROXIES}.</li>
 *   <li>From our own proxy, the client is found in {@code X-Forwarded-For}, a chain to which each proxy appends the address it received
 *       the request from: entries on the RIGHT were written by our proxies, entries on the left may be forged. So the chain is read
 *       from the right, past every address that is one of our proxies (an ingress, a load balancer, nginx), and the first address
 *       that is not is the client. Whatever a caller writes on the left never matters.</li>
 *   <li>When the topology is known exactly, {@code TRUSTED_PROXY_HOPS=n} replaces that inference: the client is the entry n places from
 *       the right (1 = the address nginx appended, 2 = a load balancer in front of nginx as well).</li>
 *   <li>{@code CF-Connecting-IP} is used only when {@code TRUST_CF_CONNECTING_IP=true}, for a site behind Cloudflare whose origin accepts
 *       Cloudflare's traffic only: Cloudflare overwrites that header, nobody else does. Cloudflare's own edge addresses are public, so
 *       without that setting (or {@code TRUSTED_PROXIES} naming them) everyone behind the same edge address counts as one client.</li>
 * </ol>
 * Settings, as environment variables (a JVM property of the dotted name overrides them, which is how the tests set them):
 * {@code TRUSTED_PROXIES} ({@code app.security.trusted-proxies}: more proxy addresses or CIDR ranges, comma separated),
 * {@code TRUSTED_PROXY_HOPS} ({@code app.security.trusted-proxy-hops}: unset by default) and {@code TRUST_CF_CONNECTING_IP}
 * ({@code app.security.trust-cf-connecting-ip}: false by default).
 *
 * <p><b>The request is unwrapped first.</b> The application runs with {@code server.forward-headers-strategy=framework}, which wraps
 * every request in Spring's {@code ForwardedHeaderFilter}. That wrapper hides {@code X-Forwarded-For} and answers
 * {@code getRemoteAddr()} with the FIRST entry of it, that is, with whatever the caller wrote. Reading either from the wrapper would
 * rebuild the very bypass this class exists to close, so the address and the headers are read from the container's own request.
 *
 * <p><b>Known limit.</b> A caller that itself sits on a private network and reaches the API directly (a colleague on the office LAN
 * calling the published backend port, not the site) is believed about its own forwarding header. Do not publish the backend port.
 */
public final class ClientIpUtil {

    private static final Pattern IPV4 = Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$");
    private static final Pattern IPV6 = Pattern.compile("^[0-9a-fA-F:.]{2,45}$");

    /** Addresses that can only be a proxy of ours, never a client on the internet. */
    private static final String[] PRIVATE_RANGES = {
            "127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10",
            "::1/128", "fc00::/7", "fe80::/10"
    };

    private ClientIpUtil() {}

    public static String getClientIp(HttpServletRequest request) {
        if (request == null) {
            return "127.0.0.1";
        }

        HttpServletRequest raw = unwrap(request);
        String peer = cleanIp(raw.getRemoteAddr());
        if (!isOwnProxy(peer)) {
            return peer;   // straight from the internet: whatever its headers say, it is the caller's own words
        }

        if (trustCloudflareHeader()) {
            String cf = literalOrNull(raw.getHeader("CF-Connecting-IP"));
            if (cf != null) return cf;
        }

        String fromChain = fromForwardedChain(raw.getHeader("X-Forwarded-For"), configuredHops());
        if (fromChain != null) return fromChain;

        String realIp = literalOrNull(raw.getHeader("X-Real-IP"));   // set by nginx from the connection it accepted
        if (realIp != null) return realIp;

        return peer;
    }

    /** The container's own request, under every wrapper (Spring's ForwardedHeaderFilter, Spring Security's, ...). */
    static HttpServletRequest unwrap(HttpServletRequest request) {
        HttpServletRequest current = request;
        for (int depth = 0; depth < 16 && current instanceof HttpServletRequestWrapper wrapper
                && wrapper.getRequest() instanceof HttpServletRequest inner; depth++) {
            current = inner;
        }
        return current;
    }

    /**
     * The client in an X-Forwarded-For chain. With {@code hops} (the exact number of our proxies) it is the entry that many places from
     * the right; without, the first address from the right that is not one of our proxies, or the rightmost entry when all are.
     */
    static String fromForwardedChain(String header, Integer hops) {
        if (header == null || header.isBlank()) return null;
        String[] parts = header.split(",");

        if (hops != null) {
            for (int i = Math.max(0, parts.length - hops); i < parts.length; i++) {
                String ip = literalOrNull(parts[i]);   // a name or junk cannot be a client: never resolved, move on
                if (ip != null) return ip;
            }
            return null;
        }

        String rightmost = null;
        for (int i = parts.length - 1; i >= 0; i--) {
            String ip = literalOrNull(parts[i]);
            if (ip == null) continue;
            if (rightmost == null) rightmost = ip;
            if (!isOwnProxy(ip)) return ip;
        }
        return rightmost;   // every hop is on a private network: the one nearest to us is the best answer there is
    }

    public static String cleanIp(String rawIp) {
        if (rawIp == null || rawIp.isBlank() || "unknown".equalsIgnoreCase(rawIp.trim())) {
            return "127.0.0.1";
        }
        String ip = rawIp.trim();
        // Remove IPv6 brackets if any: [::1] or [::1]:port
        if (ip.startsWith("[") && ip.contains("]")) {
            int closeBracket = ip.indexOf("]");
            ip = ip.substring(1, closeBracket);
        } else if (ip.contains(":") && !ip.contains("::") && ip.indexOf(":") == ip.lastIndexOf(":")) {
            // IPv4 with port: 192.168.1.1:8080
            ip = ip.substring(0, ip.indexOf(":"));
        }
        // Normalize IPv6 localhost "0:0:0:0:0:0:0:1" and "::1" to "127.0.0.1"
        if ("0:0:0:0:0:0:0:1".equals(ip) || "::1".equals(ip) || "localhost".equalsIgnoreCase(ip)) {
            return "127.0.0.1";
        }
        return ip.isEmpty() ? "127.0.0.1" : ip;
    }

    /** The cleaned address if it is a literal IPv4 / IPv6 address, else null. Never asks DNS: a name is rejected by shape first. */
    private static String literalOrNull(String raw) {
        if (raw == null || raw.isBlank() || "unknown".equalsIgnoreCase(raw.trim())) return null;
        String ip = cleanIp(raw);
        return isIpLiteral(ip) ? ip : null;
    }

    static boolean isIpLiteral(String ip) {
        if (ip == null) return false;
        var v4 = IPV4.matcher(ip);
        if (v4.matches()) {
            for (int i = 1; i <= 4; i++) if (Integer.parseInt(v4.group(i)) > 255) return false;
            return true;
        }
        return ip.indexOf(':') >= 0 && IPV6.matcher(ip).matches();
    }

    /** Is this one of our own proxies: an address on a private network, or one listed in TRUSTED_PROXIES? */
    static boolean isOwnProxy(String ip) {
        if (!isIpLiteral(ip)) return false;
        byte[] address = bytesOf(ip);
        if (address == null) return false;
        for (String range : PRIVATE_RANGES) if (inRange(address, range)) return true;
        String extra = setting("TRUSTED_PROXIES", "app.security.trusted-proxies");
        if (extra != null) {
            for (String range : extra.split(",")) {
                if (!range.isBlank() && inRange(address, range.trim())) return true;
            }
        }
        return false;
    }

    /** The address bytes of a literal (an IPv4-mapped IPv6 address is read as the IPv4 address it carries), or null. */
    private static byte[] bytesOf(String literal) {
        try {
            return InetAddress.getByName(literal).getAddress();   // a literal: never a lookup
        } catch (UnknownHostException e) {
            return null;
        }
    }

    /** {@code range} is "a.b.c.d", "a.b.c.d/n", or the IPv6 forms of those; a malformed one matches nothing. */
    private static boolean inRange(byte[] address, String range) {
        String base = range;
        int bits = -1;
        int slash = range.indexOf('/');
        if (slash >= 0) {
            base = range.substring(0, slash).trim();
            try {
                bits = Integer.parseInt(range.substring(slash + 1).trim());
            } catch (NumberFormatException e) {
                return false;
            }
        }
        if (!isIpLiteral(base)) return false;
        byte[] net = bytesOf(base);
        if (net == null || net.length != address.length) return false;   // an IPv4 range never matches an IPv6 address
        if (bits < 0) bits = net.length * 8;
        if (bits > net.length * 8) return false;
        int whole = bits / 8;
        for (int i = 0; i < whole; i++) if (address[i] != net[i]) return false;
        int rest = bits % 8;
        if (rest == 0) return true;
        int mask = (0xFF << (8 - rest)) & 0xFF;
        return (address[whole] & mask) == (net[whole] & mask);
    }

    /** The exact number of our proxies in front of the API, or null (the default) to work it out from the addresses. */
    private static Integer configuredHops() {
        String v = setting("TRUSTED_PROXY_HOPS", "app.security.trusted-proxy-hops");
        if (v == null) return null;
        try {
            return Math.max(1, Math.min(Integer.parseInt(v.trim()), 5));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean trustCloudflareHeader() {
        return Boolean.parseBoolean(setting("TRUST_CF_CONNECTING_IP", "app.security.trust-cf-connecting-ip"));
    }

    /** The JVM property, else the environment variable; blank counts as unset (a compose file passes an empty value through). */
    private static String setting(String env, String property) {
        String v = System.getProperty(property);
        if (v == null || v.isBlank()) v = System.getenv(env);
        return v == null || v.isBlank() ? null : v;
    }
}
