package com.ofps.common;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NoteTextTest {

    @Test
    void trimsAndKeepsNull() {
        assertThat(NoteText.limit(null, "The note")).isNull();
        assertThat(NoteText.limit("  hi  ", "The note")).isEqualTo("hi");
        assertThat(NoteText.limit("   ", "The note")).isEmpty();
    }

    @Test
    void exactlyTheLimitIsFine_oneOverIsA400WithAMessage() {
        assertThat(NoteText.limit("a".repeat(NoteText.MAX), "The note")).hasSize(500);
        assertThatThrownBy(() -> NoteText.limit("a".repeat(NoteText.MAX + 1), "The rejection reason"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).isEqualTo("The rejection reason must be 500 characters or fewer (it is 501).");
                });
    }

    @Test
    void spacesAroundTheTextDoNotCountAgainstTheLimit() {
        assertThat(NoteText.limit("  " + "a".repeat(500) + "  ", "The note")).hasSize(500);
    }

    @Test
    void longerDescriptionsHaveTheirOwnLimit() {
        assertThat(NoteText.limit("a".repeat(NoteText.LONG_MAX), "The description", NoteText.LONG_MAX)).hasSize(2000);
        assertThatThrownBy(() -> NoteText.limit("a".repeat(2001), "The description", NoteText.LONG_MAX))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("2000 characters");
    }
}
