package com.orthoflow.quote.infrastructure;

import com.orthoflow.quote.domain.model.Quote;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface QuoteJpaRepository extends JpaRepository<Quote, UUID> {

    List<Quote> findTop200ByPatientIdOrderByCreatedAtDesc(UUID patientId);

    List<Quote> findTop200ByOrderByCreatedAtDesc();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT q FROM Quote q WHERE q.id = :id")
    Optional<Quote> findByIdForUpdate(@Param("id") UUID id);
}
