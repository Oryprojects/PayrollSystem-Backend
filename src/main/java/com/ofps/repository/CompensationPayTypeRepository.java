package com.ofps.repository;

import com.ofps.model.CompensationPayType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface CompensationPayTypeRepository extends JpaRepository<CompensationPayType, String> {
    List<CompensationPayType> findAllByOrderBySortOrderAsc();
}
