package com.ofps.service;

import com.ofps.model.CompensationPayType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The tests of the pay structure run against {@link PayStructureFixture}; the database starts with what V106 inserts. This test reads
 * the migration and proves they are the same rows, so no test passes against a structure the database does not have.
 */
class PayStructureSeedTest {

    private static final Pattern ROW = Pattern.compile(
            "\\('([A-Z_]+)', '([A-Z_]+)', '([^']*)', '([A-Z_]+)', ([0-9.]+), ([0-9.]+), ([0-9]+), (TRUE|FALSE), ([0-9]+),");

    private String read(String path) throws Exception {
        try (InputStream in = getClass().getResourceAsStream(path)) {
            assertThat(in).as(path + " is on the classpath").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private String migration() throws Exception {
        return read("/db/migration/V106__compensation_pay_structure.sql");
    }

    @Test
    @DisplayName("the fixture's rows are exactly the rows V106, V110 and V123 leave in place, field by field and in screen order")
    void theFixtureIsTheMigrationsSeed() throws Exception {
        List<java.util.regex.MatchResult> rows = new java.util.ArrayList<>();
        for (String sql : List.of(migration(), read("/db/migration/V110__intern_to_full_time.sql"))) {
            Matcher found = ROW.matcher(sql);
            while (found.find()) rows.add(found.toMatchResult());
        }
        String v123 = read("/db/migration/V123__uncapped_raise_percentage.sql");
        assertThat(v123).contains("SET min_value = 0, max_value = 0")
                .contains("'ANNUAL_INCREMENT'")
                .contains("'PROMOTION_INCREMENT'");
        rows.sort(java.util.Comparator.comparingInt(r -> Integer.parseInt(r.group(9))));
        List<CompensationPayType> fixture = PayStructureFixture.seed();

        int i = 0;
        for (java.util.regex.MatchResult m : rows) {
            assertThat(i).as("the migrations have more rows than the fixture").isLessThan(fixture.size());
            CompensationPayType t = fixture.get(i++);
            assertThat(t.getCode()).isEqualTo(m.group(1));
            assertThat(t.getKind().name()).as(t.getCode()).isEqualTo(m.group(2));
            assertThat(t.getLabel()).as(t.getCode()).isEqualTo(m.group(3));
            assertThat(t.getBasis()).as(t.getCode()).isEqualTo(m.group(4));
            boolean uncappedByV123 = "ANNUAL_INCREMENT".equals(t.getCode()) || "PROMOTION_INCREMENT".equals(t.getCode());
            assertThat(t.getMinValue()).as(t.getCode() + " least").isEqualByComparingTo(uncappedByV123 ? BigDecimal.ZERO : new BigDecimal(m.group(5)));
            assertThat(t.getMaxValue()).as(t.getCode() + " most").isEqualByComparingTo(uncappedByV123 ? BigDecimal.ZERO : new BigDecimal(m.group(6)));
            assertThat(t.getMaxPerYear()).as(t.getCode() + " times a year").isEqualTo(Integer.parseInt(m.group(7)));
            assertThat(t.isManual()).as(t.getCode() + " manual").isEqualTo(Boolean.parseBoolean(m.group(8)));
            assertThat(t.getSortOrder()).as(t.getCode() + " order").isEqualTo(Integer.parseInt(m.group(9)));
        }
        assertThat(i).as("the migration and the fixture have the same number of rows").isEqualTo(fixture.size());
    }

    @Test
    @DisplayName("the note under each pay type says what the pay is for and states no figure: Admin can change the figures, and a note "
            + "saying \"up to four a year\" beside a 6 would be wrong (found on the real stack)")
    void theNotesStateNoFigures() throws Exception {
        Matcher m = Pattern.compile("^UPDATE compensation_pay_types SET note = '((?:[^']|'')*)' WHERE code = '([A-Z_]+)';$", Pattern.MULTILINE)
                .matcher(read("/db/migration/V107__compensation_pay_type_notes_without_figures.sql"));
        Map<String, String> notes = new LinkedHashMap<>();
        while (m.find()) {
            notes.put(m.group(2), m.group(1).replace("''", "'"));
        }

        assertThat(notes.keySet()).as("V107 gives every pay type V106 seeds a note, and only those")
                .containsExactlyInAnyOrderElementsOf(PayStructureFixture.seed().stream().map(CompensationPayType::getCode)
                        .filter(code -> !code.equals("INTERN_CONVERSION")).toList());
        // V110 adds its type with the note already in it, held to the same rule
        Matcher conversion = Pattern.compile("FALSE, 25,\\s*'((?:[^']|'')*)'\\)").matcher(read("/db/migration/V110__intern_to_full_time.sql"));
        assertThat(conversion.find()).isTrue();
        notes.put("INTERN_CONVERSION", conversion.group(1).replace("''", "'"));
        notes.forEach((code, note) -> {
            assertThat(note).as(code).isNotBlank().hasSizeLessThanOrEqualTo(300);            // the column is VARCHAR(300)
            assertThat(note).as(code + ": no digit, rupee sign or percent").doesNotContainPattern("[0-9\u20B9%]");
            assertThat(note.toLowerCase()).as(code + ": no count or limit in words")
                    .doesNotContainPattern("\\b(once|twice|times|a year|every year|up to|at most|at least|least|most)\\b");
        });
    }

    @Test
    @DisplayName("the starting structure is a sensible one for an IT company: every figure inside the bounds an Admin save is held to")
    void theStartingStructureIsWithinItsOwnBounds() {
        for (CompensationPayType t : PayStructureFixture.seed()) {
            if (!t.isManual()) continue;              // what the system makes has no figures to edit
            CompensationStructure.validate(t, t.getMinValue(), t.getMaxValue(), t.getMaxPerYear());
        }
    }

    @Test
    @DisplayName("a raise type is measured in percent, a payment type in rupees or a share of CTC, a skipped month in months of pay")
    void basesFitTheKinds() {
        for (CompensationPayType t : PayStructureFixture.seed()) {
            switch (t.getKind()) {
                case INCREMENT -> assertThat(t.getBasis()).as(t.getCode()).isEqualTo("PERCENT_OF_CTC");
                case ARREARS -> assertThat(t.getBasis()).as(t.getCode()).isIn("RUPEES", "MONTHS_OF_PAY");
                default -> assertThat(t.getBasis()).as(t.getCode()).isIn("RUPEES", "PERCENT_OF_CTC");
            }
        }
    }
}
