package com.ofps.config;

import com.ofps.common.SalaryStructure;
import com.ofps.repository.CompanySettingsRepository;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

/**
 * Gives {@link SalaryStructure} the Settings it needs (PF ceiling, PF for interns), read fresh each time a CTC or gross is worked
 * out, so a change in Settings counts at once on every server instance. The same reading as PayrollService: no settings row
 * means the company defaults (ceiling on, no PF for interns).
 */
@Component
public class SalaryStructurePolicyBinder implements InitializingBean {

    private final CompanySettingsRepository settings;

    public SalaryStructurePolicyBinder(CompanySettingsRepository settings) {
        this.settings = settings;
    }

    @Override
    public void afterPropertiesSet() {
        SalaryStructure.bindPolicy(() -> settings.findAll().stream().findFirst()
                .map(s -> new SalaryStructure.Policy(Boolean.TRUE.equals(s.getPfApplyStatutoryCeiling()), Boolean.TRUE.equals(s.getPfForInterns())))
                .orElse(SalaryStructure.Policy.DEFAULT));
    }
}
