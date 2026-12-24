package com.ofps.repository;

import com.ofps.model.TwoFactorBackupCode;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TwoFactorBackupCodeRepository extends JpaRepository<TwoFactorBackupCode, Long> {
    List<TwoFactorBackupCode> findByUserIdAndUsedFalse(Long userId);
    void deleteByUserId(Long userId);
}
