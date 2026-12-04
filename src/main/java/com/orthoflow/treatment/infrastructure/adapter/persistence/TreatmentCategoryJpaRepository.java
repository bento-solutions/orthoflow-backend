package com.orthoflow.treatment.infrastructure.adapter.persistence;

import com.orthoflow.treatment.domain.model.TreatmentCategory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

/** The clinic's treatment types; the tenant filter keeps every query to the signed-in clinic. */
public interface TreatmentCategoryJpaRepository extends JpaRepository<TreatmentCategory, UUID> {

    List<TreatmentCategory> findAllByOrderBySortOrderAscNameAsc();
}
