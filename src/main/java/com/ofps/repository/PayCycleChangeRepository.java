package com.ofps.repository;

import com.ofps.model.PayCycleChange;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;

public interface PayCycleChangeRepository extends JpaRepository<PayCycleChange, LocalDate> {
}
