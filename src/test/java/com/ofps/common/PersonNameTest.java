package com.ofps.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Owner, 2026-12-23: the surname initial is kept as the last name; names are printed without initials. */
class PersonNameTest {

    @Test
    void aSurnameWrittenOutIsPartOfTheFullName() {
        assertThat(PersonName.full("Harika", "Devineni")).isEqualTo("Harika Devineni");
        assertThat(PersonName.full("Sri  Lakshmi ", " Nandi")).isEqualTo("Sri Lakshmi Nandi");
    }

    @Test
    void aOneLetterLastNameIsAnInitialAndIsNotPrinted() {
        assertThat(PersonName.full("Thanusree", "C")).isEqualTo("Thanusree");
        assertThat(PersonName.full("Sri Lakshmi", "n")).isEqualTo("Sri Lakshmi");
        assertThat(PersonName.full("", "C")).as("nothing else to print").isEqualTo("C");
        assertThat(PersonName.initial("C")).as("the ID is still made from it").isEqualTo("C");
    }

    @Test
    void theInitialStaysWhenTheNameIsChangedAsOne() {
        assertThat(PersonName.follow("Thanusree Sai", "C")).isEqualTo(new PersonName.Parts("Thanusree Sai", "C"));
        assertThat(PersonName.follow("Ravi", "Kumar")).as("a surname the new name drops is not kept")
                .isEqualTo(new PersonName.Parts("Ravi", ""));
    }
}
