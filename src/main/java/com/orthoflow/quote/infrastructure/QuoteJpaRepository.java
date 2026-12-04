package com.orthoflow.quote.infrastructure;

import com.orthoflow.quote.domain.model.Quote;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface QuoteJpaRepository extends JpaRepository<Quote, UUID> {

    /** The devis this reader may see: a private one only by its author, or by anyone who sees all (an admin). */
    @Query("""
            SELECT q FROM Quote q
            WHERE (q.privateToAuthor = false OR :seeAll = true OR q.createdBy = :reader)
            ORDER BY q.createdAt DESC""")
    List<Quote> findVisible(@Param("reader") UUID reader, @Param("seeAll") boolean seeAll, Pageable page);

    @Query("""
            SELECT q FROM Quote q
            WHERE q.patientId = :patientId AND (q.privateToAuthor = false OR :seeAll = true OR q.createdBy = :reader)
            ORDER BY q.createdAt DESC""")
    List<Quote> findVisibleByPatient(@Param("patientId") UUID patientId, @Param("reader") UUID reader,
                                     @Param("seeAll") boolean seeAll, Pageable page);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT q FROM Quote q WHERE q.id = :id")
    Optional<Quote> findByIdForUpdate(@Param("id") UUID id);
}
