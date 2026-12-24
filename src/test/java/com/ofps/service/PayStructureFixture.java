package com.ofps.service;

import com.ofps.model.CompensationPayType;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.CompensationPayTypeRepository;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The starting pay structure of V106 as rows, and a real {@link CompensationStructure} reading them, for the tests of everything that
 * is checked against the structure. {@code PayStructureSeedTest} proves these rows are the migration's own, so a test never runs
 * against a structure the database does not have.
 */
public final class PayStructureFixture {

    private PayStructureFixture() {}

    private static CompensationPayType row(String code, Kind kind, String label, String basis, String min, String max, int perYear,
                                           boolean manual, int sort) {
        CompensationPayType t = new CompensationPayType();
        t.setCode(code);
        t.setKind(kind);
        t.setLabel(label);
        t.setBasis(basis);
        t.setMinValue(new BigDecimal(min));
        t.setMaxValue(new BigDecimal(max));
        t.setMaxPerYear(perYear);
        t.setManual(manual);
        t.setSortOrder(sort);
        return t;
    }

    /** The rows V106 + V110 + V123 seed, in the same order. */
    public static List<CompensationPayType> seed() {
        List<CompensationPayType> rows = new ArrayList<>();
        rows.add(row("ANNUAL_INCREMENT", Kind.INCREMENT, "Annual increment (appraisal)", "PERCENT_OF_CTC", "0.00", "0.00", 1, true, 10));
        rows.add(row("PROMOTION_INCREMENT", Kind.INCREMENT, "Promotion or role-change increment", "PERCENT_OF_CTC", "0.00", "0.00", 1, true, 20));
        rows.add(row("INTERN_CONVERSION", Kind.INCREMENT, "Intern to Full-Time", "PERCENT_OF_CTC", "0.00", "100.00", 0, false, 25));   // V110
        rows.add(row("PERFORMANCE_BONUS", Kind.BONUS, "Annual performance bonus (variable pay)", "PERCENT_OF_CTC", "5.00", "20.00", 1, true, 30));
        rows.add(row("FESTIVAL_BONUS", Kind.BONUS, "Festival bonus (Diwali)", "RUPEES", "2000.00", "25000.00", 1, true, 40));
        rows.add(row("SPOT_AWARD", Kind.BONUS, "Spot award (recognition)", "RUPEES", "1000.00", "10000.00", 4, true, 50));
        rows.add(row("REFERRAL_BONUS", Kind.BONUS, "Referral bonus", "RUPEES", "5000.00", "50000.00", 6, true, 60));
        rows.add(row("RETENTION_BONUS", Kind.BONUS, "Joining or retention bonus", "PERCENT_OF_CTC", "5.00", "25.00", 1, true, 70));
        rows.add(row("QUARTERLY_PERFORMANCE_ALLOWANCE", Kind.PERFORMANCE_ALLOWANCE, "Quarterly performance allowance", "RUPEES", "1500.00", "15000.00", 4, true, 80));
        rows.add(row("ARREARS_INCREMENT", Kind.ARREARS, "Arrears: raise difference for past months", "RUPEES", "0.00", "10000000.00", 0, false, 90));
        rows.add(row("ARREARS_SKIPPED_SALARY", Kind.ARREARS, "Arrears: salary of a skipped month", "MONTHS_OF_PAY", "0.25", "1.00", 12, true, 100));
        return rows;
    }

    /** A pay type repository serving these rows (changes saved to a row are seen by the next read, as in the database). */
    public static CompensationPayTypeRepository repository(List<CompensationPayType> rows) {
        CompensationPayTypeRepository repo = mock(CompensationPayTypeRepository.class);
        when(repo.findAllByOrderBySortOrderAsc()).thenAnswer(i -> List.copyOf(rows));
        when(repo.findById(anyString())).thenAnswer(i -> rows.stream().filter(t -> t.getCode().equals(i.getArgument(0))).findFirst());
        when(repo.save(org.mockito.ArgumentMatchers.any(CompensationPayType.class))).thenAnswer(i -> i.getArgument(0));
        return repo;
    }

    /** A real structure over the starting rows. */
    public static CompensationStructure structure(CompanySettingsRepository settings, AuditLogService audit) {
        return structure(repository(seed()), settings, audit, null);
    }

    public static CompensationStructure structure(CompensationPayTypeRepository repo, CompanySettingsRepository settings, AuditLogService audit,
                                                  org.springframework.context.ApplicationEventPublisher events) {
        CompensationStructure s = new CompensationStructure();
        org.springframework.test.util.ReflectionTestUtils.setField(s, "payTypes", repo);
        org.springframework.test.util.ReflectionTestUtils.setField(s, "settings", settings);
        org.springframework.test.util.ReflectionTestUtils.setField(s, "auditLogService", audit);
        org.springframework.test.util.ReflectionTestUtils.setField(s, "events", events);
        return s;
    }

    public static Optional<CompensationPayType> find(List<CompensationPayType> rows, String code) {
        return rows.stream().filter(t -> t.getCode().equals(code)).findFirst();
    }
}
