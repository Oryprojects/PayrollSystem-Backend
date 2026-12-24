package com.ofps.common;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConfigScopeTest {

    @Test
    void outsideAScopeEveryReadGoesToTheLoader() {
        AtomicInteger loads = new AtomicInteger();
        ConfigScope.memo("k", loads::incrementAndGet);
        ConfigScope.memo("k", loads::incrementAndGet);
        assertThat(loads.get()).isEqualTo(2);
        assertThat(ConfigScope.active()).isFalse();
    }

    @Test
    void insideAScopeEachKeyIsLoadedOnceEvenWhenTheValueIsNull() {
        AtomicInteger loads = new AtomicInteger();
        ConfigScope.run(() -> {
            for (int i = 0; i < 5; i++) {
                assertThat(ConfigScope.<String>memo("a", () -> { loads.incrementAndGet(); return "x"; })).isEqualTo("x");
                assertThat(ConfigScope.<String>memo("nothing", () -> { loads.incrementAndGet(); return null; })).isNull();
            }
        });
        assertThat(loads.get()).isEqualTo(2);
    }

    @Test
    void aNewScopeSeesFreshValuesSoASavedSettingAppliesToTheNextRequest() {
        AtomicInteger setting = new AtomicInteger(1);
        int first = ConfigScope.run(() -> ConfigScope.memo("s", setting::get));
        setting.set(2);                                   // an admin saves a new value between requests
        int second = ConfigScope.run(() -> ConfigScope.memo("s", setting::get));
        assertThat(first).isEqualTo(1);
        assertThat(second).isEqualTo(2);
    }

    @Test
    void nestedScopesShareTheOuterMemoAndOnlyTheOutermostCloses() {
        AtomicInteger loads = new AtomicInteger();
        ConfigScope.run(() -> {
            ConfigScope.memo("k", loads::incrementAndGet);
            ConfigScope.run(() -> ConfigScope.memo("k", loads::incrementAndGet));
            assertThat(ConfigScope.active()).as("inner run must not close the outer scope").isTrue();
            ConfigScope.memo("k", loads::incrementAndGet);
        });
        assertThat(loads.get()).isEqualTo(1);
        assertThat(ConfigScope.active()).isFalse();
    }

    @Test
    void anExceptionStillClosesTheScope() {
        assertThatThrownBy(() -> ConfigScope.run(() -> { throw new IllegalStateException("boom"); }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(ConfigScope.active()).isFalse();
    }
}
