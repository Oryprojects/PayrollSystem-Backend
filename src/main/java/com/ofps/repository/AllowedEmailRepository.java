package com.ofps.repository;

import com.ofps.model.AllowedEmail;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface AllowedEmailRepository extends JpaRepository<AllowedEmail, Long> {
    Optional<AllowedEmail> findByEmailIgnoreCase(String email);
}
