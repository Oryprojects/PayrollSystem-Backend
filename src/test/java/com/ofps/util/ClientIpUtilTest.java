package com.ofps.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.filter.ForwardedHeaderFilter;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The sign-in throttle counts failures per (client address, username). The address used to come from headers the caller writes, so a
 * caller choosing a new address on every attempt was never counted twice: unlimited password guesses. These pin who is believed.
 */
class ClientIpUtilTest {

    private static final String NGINX = "172.18.0.3";          // the frontend container, on the docker network
    private static final String INGRESS = "10.42.0.9";         // an ingress controller pod in front of nginx, on the cluster network
    private static final String CLIENT = "203.0.113.7";         // an address on the internet

    @AfterEach
    void clearSettings() {
        System.clearProperty("app.security.trusted-proxy-hops");
        System.clearProperty("app.security.trust-cf-connecting-ip");
        System.clearProperty("app.security.trusted-proxies");
    }

    private static MockHttpServletRequest from(String peer) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setRemoteAddr(peer);
        return r;
    }

    @Test
    @DisplayName("a caller that reached us directly from the internet is counted under its own connection, whatever headers it sends")
    void directCallerCannotChooseItsAddress() {
        MockHttpServletRequest r = from("198.51.100.20");
        r.addHeader("X-Forwarded-For", "1.2.3.4");
        r.addHeader("CF-Connecting-IP", "5.6.7.8");
        r.addHeader("X-Real-IP", "9.9.9.9");

        assertThat(ClientIpUtil.getClientIp(r)).isEqualTo("198.51.100.20");
    }

    @Test
    @DisplayName("behind nginx the client is the address nginx appended, not an entry the caller put on the left")
    void forgedLeftEntriesAreIgnored() {
        MockHttpServletRequest first = from(NGINX);
        first.addHeader("X-Forwarded-For", "1.1.1.1, " + CLIENT);        // nginx: $proxy_add_x_forwarded_for
        MockHttpServletRequest second = from(NGINX);
        second.addHeader("X-Forwarded-For", "2.2.2.2, 3.3.3.3, " + CLIENT);

        assertThat(ClientIpUtil.getClientIp(first)).isEqualTo(CLIENT);
        assertThat(ClientIpUtil.getClientIp(second)).isEqualTo(CLIENT);   // a new fake address does not start a new bucket
    }

    @Test
    @DisplayName("with an ingress in front of nginx the client is still found: our own hops on the right are skipped")
    void ingressInFrontOfNginx() {
        MockHttpServletRequest r = from(NGINX);
        r.addHeader("X-Forwarded-For", "6.6.6.6, " + CLIENT + ", " + INGRESS);   // forged, the client, what nginx saw (the ingress)

        assertThat(ClientIpUtil.getClientIp(r)).isEqualTo(CLIENT);
    }

    @Test
    @DisplayName("a forged entry that LOOKS private cannot move the client either: only entries to the right of the client are skipped")
    void privateLookingForgeriesOnTheLeft() {
        MockHttpServletRequest r = from(NGINX);
        r.addHeader("X-Forwarded-For", "10.0.0.1, 192.168.5.5, " + CLIENT);

        assertThat(ClientIpUtil.getClientIp(r)).isEqualTo(CLIENT);
    }

    @Test
    @DisplayName("a lone X-Forwarded-For entry written by nginx is the client")
    void singleEntry() {
        MockHttpServletRequest r = from(NGINX);
        r.addHeader("X-Forwarded-For", CLIENT);

        assertThat(ClientIpUtil.getClientIp(r)).isEqualTo(CLIENT);
    }

    @Test
    @DisplayName("an IPv6 client, with or without a port, is read as written")
    void ipv6() {
        MockHttpServletRequest r = from(NGINX);
        r.addHeader("X-Forwarded-For", "2001:db8::1");
        assertThat(ClientIpUtil.getClientIp(r)).isEqualTo("2001:db8::1");

        MockHttpServletRequest withPort = from(NGINX);
        withPort.addHeader("X-Forwarded-For", "[2001:db8::2]:5555");
        assertThat(ClientIpUtil.getClientIp(withPort)).isEqualTo("2001:db8::2");
    }

    @Test
    @DisplayName("when every address in the chain is on a private network, the one nearest to us is the answer")
    void allPrivateChain() {
        MockHttpServletRequest r = from(NGINX);
        r.addHeader("X-Forwarded-For", "192.168.1.50");

        assertThat(ClientIpUtil.getClientIp(r)).isEqualTo("192.168.1.50");
    }

    @Test
    @DisplayName("TRUSTED_PROXY_HOPS = n replaces the inference: the client is the entry n places from the right")
    void explicitHops() {
        System.setProperty("app.security.trusted-proxy-hops", "2");
        MockHttpServletRequest r = from(NGINX);
        r.addHeader("X-Forwarded-For", "6.6.6.6, " + CLIENT + ", 104.16.0.1");   // forged, the client, a public edge nginx saw

        assertThat(ClientIpUtil.getClientIp(r)).isEqualTo(CLIENT);

        System.setProperty("app.security.trusted-proxy-hops", "1");
        assertThat(ClientIpUtil.getClientIp(r)).isEqualTo("104.16.0.1");
    }

    @Test
    @DisplayName("a chain shorter than the hops setting falls back to its first entry")
    void shortChain() {
        System.setProperty("app.security.trusted-proxy-hops", "3");
        MockHttpServletRequest r = from(NGINX);
        r.addHeader("X-Forwarded-For", CLIENT);

        assertThat(ClientIpUtil.getClientIp(r)).isEqualTo(CLIENT);
    }

    @Test
    @DisplayName("a blank or unreadable hops setting means 'work it out', not 'zero'")
    void blankHopsIsUnset() {
        System.setProperty("app.security.trusted-proxy-hops", "  ");
        MockHttpServletRequest r = from(NGINX);
        r.addHeader("X-Forwarded-For", "1.1.1.1, " + CLIENT + ", " + INGRESS);
        assertThat(ClientIpUtil.getClientIp(r)).isEqualTo(CLIENT);

        System.setProperty("app.security.trusted-proxy-hops", "two");
        assertThat(ClientIpUtil.getClientIp(r)).isEqualTo(CLIENT);
    }

    @Test
    @DisplayName("TRUSTED_PROXIES adds public proxy addresses (a Cloudflare edge, a public load balancer): skipped in the chain, believed as the peer")
    void trustedProxiesAddPublicProxies() {
        MockHttpServletRequest throughEdge = from(NGINX);
        throughEdge.addHeader("X-Forwarded-For", CLIENT + ", 104.16.0.1");       // the client, the edge nginx saw
        assertThat(ClientIpUtil.getClientIp(throughEdge)).isEqualTo("104.16.0.1");   // an unknown public hop: coarse but safe

        System.setProperty("app.security.trusted-proxies", "104.16.0.0/13, 198.51.100.20");
        assertThat(ClientIpUtil.getClientIp(throughEdge)).isEqualTo(CLIENT);

        MockHttpServletRequest publicLoadBalancer = from("198.51.100.20");         // peer listed: its header is believed
        publicLoadBalancer.addHeader("X-Forwarded-For", "9.9.9.9, " + CLIENT);
        assertThat(ClientIpUtil.getClientIp(publicLoadBalancer)).isEqualTo(CLIENT);
    }

    @Test
    @DisplayName("CF-Connecting-IP is ignored unless the site says it is behind Cloudflare")
    void cloudflareHeaderIsOptIn() {
        MockHttpServletRequest r = from(NGINX);
        r.addHeader("CF-Connecting-IP", "5.6.7.8");
        r.addHeader("X-Forwarded-For", CLIENT);
        assertThat(ClientIpUtil.getClientIp(r)).isEqualTo(CLIENT);

        System.setProperty("app.security.trust-cf-connecting-ip", "true");
        assertThat(ClientIpUtil.getClientIp(r)).isEqualTo("5.6.7.8");
    }

    @Test
    @DisplayName("even when trusted, CF-Connecting-IP is not read from a caller that reached us directly")
    void cloudflareHeaderNeedsOurProxyInFront() {
        System.setProperty("app.security.trust-cf-connecting-ip", "true");
        MockHttpServletRequest r = from("198.51.100.20");
        r.addHeader("CF-Connecting-IP", "5.6.7.8");

        assertThat(ClientIpUtil.getClientIp(r)).isEqualTo("198.51.100.20");
    }

    @Test
    @DisplayName("X-Real-IP, set by nginx, is used when there is no chain")
    void realIpFallback() {
        MockHttpServletRequest r = from(NGINX);
        r.addHeader("X-Real-IP", CLIENT);

        assertThat(ClientIpUtil.getClientIp(r)).isEqualTo(CLIENT);
    }

    @Test
    @DisplayName("a header entry that is not an address (a host name, junk) is never used or looked up")
    void namesAreNotAddresses() {
        MockHttpServletRequest r = from(NGINX);
        r.addHeader("X-Forwarded-For", "evil.example.com");
        r.addHeader("X-Real-IP", "not-an-ip");

        assertThat(ClientIpUtil.getClientIp(r)).isEqualTo(NGINX);

        MockHttpServletRequest octets = from(NGINX);
        octets.addHeader("X-Forwarded-For", "999.1.1.1");
        assertThat(ClientIpUtil.getClientIp(octets)).isEqualTo(NGINX);

        MockHttpServletRequest junkOnTheLeft = from(NGINX);
        junkOnTheLeft.addHeader("X-Forwarded-For", "evil.example.com, 999.1.1.1, " + CLIENT);
        assertThat(ClientIpUtil.getClientIp(junkOnTheLeft)).isEqualTo(CLIENT);
    }

    @Test
    @DisplayName("private networks are our own proxies; the internet is not")
    void whoIsOurProxy() {
        for (String ours : new String[]{"127.0.0.1", "127.5.5.5", "10.1.2.3", "172.16.0.9", "172.31.255.1", "192.168.1.5", "100.64.0.1",
                "100.127.255.254", "169.254.1.1", "fd00::1", "fc12::5", "fe80::1", "::ffff:172.18.0.3"}) {
            assertThat(ClientIpUtil.isOwnProxy(ours)).as(ours).isTrue();
        }
        for (String outside : new String[]{"8.8.8.8", "203.0.113.7", "172.32.0.1", "172.15.255.255", "100.63.0.1", "100.128.0.1",
                "2001:db8::1", "evil.example.com", ""}) {
            assertThat(ClientIpUtil.isOwnProxy(outside)).as(outside).isFalse();
        }
    }

    @Test
    @DisplayName("known limit, pinned so that changing it is a decision: a caller on a private network that reaches the API directly is believed about its header")
    void privateCallerIsBelieved() {
        MockHttpServletRequest r = from("192.168.1.50");
        r.addHeader("X-Forwarded-For", "1.2.3.4");

        assertThat(ClientIpUtil.getClientIp(r)).isEqualTo("1.2.3.4");   // which is why the backend port must not be published
    }

    @Test
    @DisplayName("ranges are matched bit by bit, IPv6 included, and a malformed entry trusts nothing")
    void rangeMatching() {
        System.setProperty("app.security.trusted-proxies", "198.18.0.0/13, 2001:db8:abcd::/48, 203.0.113.0/33, nonsense, 192.0.2.1/x, /8");
        assertThat(ClientIpUtil.isOwnProxy("198.18.0.1")).isTrue();
        assertThat(ClientIpUtil.isOwnProxy("198.16.0.0")).isTrue();        // 198.18.0.0/13 is the block 198.16.0.0 - 198.23.255.255
        assertThat(ClientIpUtil.isOwnProxy("198.23.255.255")).isTrue();    // ...and ends here
        assertThat(ClientIpUtil.isOwnProxy("198.24.0.1")).isFalse();
        assertThat(ClientIpUtil.isOwnProxy("198.15.255.255")).isFalse();
        assertThat(ClientIpUtil.isOwnProxy("2001:db8:abcd:1::5")).isTrue();
        assertThat(ClientIpUtil.isOwnProxy("2001:db8:abce::5")).isFalse();
        assertThat(ClientIpUtil.isOwnProxy("203.0.113.9")).isFalse();      // /33 is not a range
        assertThat(ClientIpUtil.isOwnProxy("192.0.2.1")).isFalse();        // "/x" is not a range
    }

    /** The request as the controllers get it in production: after Spring's ForwardedHeaderFilter (server.forward-headers-strategy=framework). */
    private static HttpServletRequest afterSpringsForwardedHeaderFilter(MockHttpServletRequest raw) {
        AtomicReference<HttpServletRequest> seen = new AtomicReference<>();
        try {
            new ForwardedHeaderFilter().doFilter(raw, new MockHttpServletResponse(), (req, res) -> seen.set((HttpServletRequest) req));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return seen.get();
    }

    @Test
    @DisplayName("Spring's own filter must not undo it: it answers getRemoteAddr() with the caller's first X-Forwarded-For entry and hides the header")
    void springsForwardedHeaderFilterDoesNotHideTheTruth() {
        MockHttpServletRequest raw = from(NGINX);
        raw.addHeader("X-Forwarded-For", "6.6.6.6, " + CLIENT);
        HttpServletRequest wrapped = afterSpringsForwardedHeaderFilter(raw);

        // what the application used to be handed: the caller's own claim, and no header left to check it against
        assertThat(wrapped.getRemoteAddr()).isEqualTo("6.6.6.6");
        assertThat(wrapped.getHeader("X-Forwarded-For")).isNull();

        assertThat(ClientIpUtil.getClientIp(wrapped)).isEqualTo(CLIENT);
    }

    @Test
    @DisplayName("a caller on the internet that sends X-Forwarded-For is still counted under its own connection, after Spring's filter")
    void directInternetCallerAfterSpringsFilter() {
        MockHttpServletRequest raw = from("198.51.100.20");
        raw.addHeader("X-Forwarded-For", "1.2.3.4");

        assertThat(ClientIpUtil.getClientIp(afterSpringsForwardedHeaderFilter(raw))).isEqualTo("198.51.100.20");
    }

    @Test
    @DisplayName("every wrapper is looked through, however many")
    void unwrapsEveryWrapper() {
        MockHttpServletRequest raw = from(NGINX);
        raw.addHeader("X-Forwarded-For", "9.9.9.9, " + CLIENT);
        HttpServletRequest twice = new HttpServletRequestWrapper(new HttpServletRequestWrapper(raw));

        assertThat(ClientIpUtil.unwrap(twice)).isSameAs(raw);
        assertThat(ClientIpUtil.getClientIp(twice)).isEqualTo(CLIENT);
    }

    @Test
    @DisplayName("no request, no peer: loopback, as before")
    void defaults() {
        assertThat(ClientIpUtil.getClientIp(null)).isEqualTo("127.0.0.1");
        assertThat(ClientIpUtil.getClientIp(new MockHttpServletRequest())).isEqualTo("127.0.0.1");
        assertThat(ClientIpUtil.cleanIp("::1")).isEqualTo("127.0.0.1");
        assertThat(ClientIpUtil.cleanIp("192.168.1.1:8080")).isEqualTo("192.168.1.1");
    }
}
