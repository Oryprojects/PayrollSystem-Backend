package com.ofps.service;

import com.ofps.model.SalaryComponent;
import com.ofps.model.SalaryComponentHistory;
import com.ofps.repository.SalaryComponentRepository;
import com.ofps.repository.SalaryComponentHistoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class SalaryComponentService {

    private final SalaryComponentRepository repository;
    private final SalaryComponentHistoryRepository historyRepository;

    // CLAUDE.md §6.1: Basic 40 / HRA 20 / Conveyance 11.25 / Medical 6.25 / Special 22.5
    // is a fixed split, not admin-configurable — "No DA. No per-employee overrides."
    // A 2026-07-29 Settings edit drifted CONV/MEDICAL/SPECIAL off-spec and was live
    // through a PAID payroll run before being caught and corrected 2026-08-11. These
    // five codes are locked here so the same drift can't happen again silently.
    private static final Set<String> FIXED_SPLIT_CODES =
            Set.of("BASIC", "HRA", "CONV", "MEDICAL", "SPECIAL");

    public List<SalaryComponent> getAllComponents() {
        return repository.findAllByOrderByDisplayOrderAsc();
    }

    public List<SalaryComponent> getActiveComponents() {
        return repository.findByActiveOrderByDisplayOrderAsc(true);
    }

    @Transactional
    public SalaryComponent updateComponent(Long id, SalaryComponent updated) {
        SalaryComponent existing = repository.findById(id)
            .orElseThrow(() -> new RuntimeException("Component not found: " + id));

        if (existing.isStatutory() && !updated.isActive()) {
            throw new RuntimeException(
                "Statutory component '" + existing.getCode() + "' cannot be deactivated."
            );
        }

        boolean isFixedSplit = FIXED_SPLIT_CODES.contains(existing.getCode().toUpperCase());

        if (isFixedSplit && !updated.isActive()) {
            throw new RuntimeException(
                "'" + existing.getCode() + "' is part of the fixed 40/20/11.25/6.25/22.5 salary "
                    + "split (CLAUDE.md §6.1) and cannot be deactivated."
            );
        }

        if (isFixedSplit && updated.getPercentage() != null
                && existing.getPercentage() != null
                && updated.getPercentage().compareTo(existing.getPercentage()) != 0) {
            throw new RuntimeException(
                "'" + existing.getCode() + "' percentage is fixed at " + existing.getPercentage()
                    + "% by the product plan (CLAUDE.md §6.1: 40/20/11.25/6.25/22.5, no per-"
                    + "employee overrides). It is not admin-configurable."
            );
        }

        String changedBy = getCurrentUser();

        if (updated.getPercentage() != null &&
            !updated.getPercentage().equals(existing.getPercentage())) {
            historyRepository.save(SalaryComponentHistory.builder()
                .componentId(id)
                .changedField("percentage")
                .oldValue(existing.getPercentage() != null
                    ? existing.getPercentage().toPlainString() + "%" : "null")
                .newValue(updated.getPercentage().toPlainString() + "%")
                .changedBy(changedBy)
                .changedAt(java.time.LocalDateTime.now())
                .build());
        }

        if (existing.isActive() != updated.isActive()) {
            historyRepository.save(SalaryComponentHistory.builder()
                .componentId(id)
                .changedField("active")
                .oldValue(String.valueOf(existing.isActive()))
                .newValue(String.valueOf(updated.isActive()))
                .changedBy(changedBy)
                .changedAt(java.time.LocalDateTime.now())
                .build());
        }

        existing.setName(updated.getName());
        existing.setPercentage(updated.getPercentage());
        existing.setFixedAmount(updated.getFixedAmount());
        existing.setActive(updated.isActive());
        existing.setDisplayOrder(updated.getDisplayOrder());
        existing.setEffectiveFrom(updated.getEffectiveFrom());

        SalaryComponent saved = repository.save(existing);
        rebalanceSpecialAllowance(saved, changedBy);
        return saved;
    }

    /**
     * Approved-change entry point — the ONLY path allowed to move a fixed-split
     * earning component's percentage (BASIC/HRA/CONV/MEDICAL/SPECIAL). Called
     * exclusively by {@link SalaryStructureChangeRequestService} once a second Admin
     * has approved the request; {@link #updateComponent} above still rejects any
     * percentage change to these five codes unconditionally, exactly as before this
     * approval flow existed — this method is not reachable from the direct-edit
     * PUT /settings/salary-components/{id} endpoint.
     */
    @Transactional
    public SalaryComponent applyApprovedPercentageChange(String code, java.math.BigDecimal newPercentage,
                                                           java.time.LocalDate effectiveFrom, String changedBy) {
        SalaryComponent existing = repository.findByCode(code)
            .orElseThrow(() -> new RuntimeException("Component not found: " + code));

        if (!FIXED_SPLIT_CODES.contains(existing.getCode().toUpperCase())) {
            throw new RuntimeException(
                "'" + code + "' is not part of the fixed salary split — edit it directly instead.");
        }

        if (existing.getPercentage() != null && newPercentage.compareTo(existing.getPercentage()) != 0) {
            historyRepository.save(SalaryComponentHistory.builder()
                .componentId(existing.getId())
                .changedField("percentage")
                .oldValue(existing.getPercentage().toPlainString() + "%")
                .newValue(newPercentage.toPlainString() + "% (approved change request)")
                .changedBy(changedBy)
                .changedAt(java.time.LocalDateTime.now())
                .build());
        }

        existing.setPercentage(newPercentage);
        if (effectiveFrom != null) existing.setEffectiveFrom(effectiveFrom);
        SalaryComponent saved = repository.save(existing);
        rebalanceSpecialAllowance(saved, changedBy);
        return saved;
    }

    // ── Keep the stored split summing to 100% (QA SET-010) ────────────────────
    // Special Allowance is the balancing component: when any OTHER earning
    // percentage changes, rebalance SPECIAL in storage so the Settings page
    // shows the same 100% split the engine actually pays. Editing SPECIAL
    // itself is rejected unless the total stays exactly 100.
    private void rebalanceSpecialAllowance(SalaryComponent saved, String changedBy) {
        if (!"EARNING".equalsIgnoreCase(saved.getComponentType()) || saved.getPercentage() == null) return;

        java.util.List<SalaryComponent> earnings = repository.findAll().stream()
            .filter(c -> "EARNING".equalsIgnoreCase(c.getComponentType()) && c.isActive()
                      && c.getPercentage() != null)
            .toList();
        java.math.BigDecimal total = earnings.stream()
            .map(SalaryComponent::getPercentage)
            .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add);

        if ("SPECIAL".equalsIgnoreCase(saved.getCode())) {
            if (total.compareTo(new java.math.BigDecimal("100")) != 0) {
                throw new RuntimeException("Earning percentages must total 100%. They now total "
                    + total.stripTrailingZeros().toPlainString()
                    + "% — adjust another component instead; Special Allowance balances automatically.");
            }
            return;
        }

        SalaryComponent special = earnings.stream()
            .filter(c -> "SPECIAL".equalsIgnoreCase(c.getCode())).findFirst().orElse(null);
        if (special == null) return;

        java.math.BigDecimal othersTotal = total.subtract(special.getPercentage());
        java.math.BigDecimal newSpecial = new java.math.BigDecimal("100").subtract(othersTotal);
        if (newSpecial.compareTo(java.math.BigDecimal.ZERO) < 0) {
            throw new RuntimeException("The other earning components total "
                + othersTotal.stripTrailingZeros().toPlainString()
                + "% — Special Allowance cannot go below 0%. Lower another component first.");
        }
        if (special.getPercentage().compareTo(newSpecial) != 0) {
            historyRepository.save(SalaryComponentHistory.builder()
                .componentId(special.getId())
                .changedField("percentage")
                .oldValue(special.getPercentage().toPlainString() + "%")
                .newValue(newSpecial.toPlainString() + "% (auto-balanced to keep 100%)")
                .changedBy(changedBy)
                .changedAt(java.time.LocalDateTime.now())
                .build());
            special.setPercentage(newSpecial);
            repository.save(special);
        }
    }

    public List<com.ofps.model.SalaryComponentHistory> getRecentHistory() {
        return historyRepository.findTop10ByOrderByChangedAtDesc();
    }

    private String getCurrentUser() {
        try {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            return auth != null ? auth.getName() : "system";
        } catch (Exception e) {
            return "system";
        }
    }

    @Transactional
    public void toggleActive(Long id) {
        SalaryComponent component = repository.findById(id)
            .orElseThrow(() -> new RuntimeException("Component not found: " + id));

        if (component.isStatutory()) {
            throw new RuntimeException(
                "Statutory component '" + component.getCode() + "' cannot be toggled."
            );
        }

        if (FIXED_SPLIT_CODES.contains(component.getCode().toUpperCase())) {
            throw new RuntimeException(
                "'" + component.getCode() + "' is part of the fixed salary split (CLAUDE.md §6.1) "
                    + "and cannot be toggled."
            );
        }

        component.setActive(!component.isActive());
        repository.save(component);
    }
}
