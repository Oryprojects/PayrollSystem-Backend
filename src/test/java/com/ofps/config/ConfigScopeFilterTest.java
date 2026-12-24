package com.ofps.config;

import com.ofps.common.ConfigScope;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConfigScopeFilterTest {

    private final ConfigScopeFilter filter = new ConfigScopeFilter();

    private boolean scopeActiveDuring(String method) throws Exception {
        AtomicBoolean seen = new AtomicBoolean();
        FilterChain chain = (req, res) -> seen.set(ConfigScope.active());
        filter.doFilter(new MockHttpServletRequest(method, "/api/anything"), new MockHttpServletResponse(), chain);
        return seen.get();
    }

    @Test
    void aGetRequestRunsInsideAScopeAndTheScopeEndsWithIt() throws Exception {
        assertThat(scopeActiveDuring("GET")).isTrue();
        assertThat(ConfigScope.active()).isFalse();
    }

    @Test
    void requestsThatWriteGetNoScopeSoTheySeeTheirOwnSavedSettings() throws Exception {
        for (String method : new String[]{"POST", "PUT", "PATCH", "DELETE"}) {
            assertThat(scopeActiveDuring(method)).as(method).isFalse();
        }
    }

    @Test
    void aFailingRequestStillClosesTheScope() {
        FilterChain boom = (req, res) -> { throw new java.io.IOException("boom"); };
        assertThatThrownBy(() -> filter.doFilter(new MockHttpServletRequest("GET", "/x"), new MockHttpServletResponse(), boom))
                .isInstanceOf(java.io.IOException.class);
        assertThat(ConfigScope.active()).isFalse();
    }
}
