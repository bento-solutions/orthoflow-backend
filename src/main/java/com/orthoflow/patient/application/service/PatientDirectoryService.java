package com.orthoflow.patient.application.service;

import com.orthoflow.common.exception.ConflictException;
import com.orthoflow.common.exception.NotFoundException;
import com.orthoflow.common.tenancy.PracticeZone;
import com.orthoflow.patient.application.dto.PatientDirectoryDtos.*;
import com.orthoflow.patient.domain.model.Insurer;
import com.orthoflow.patient.domain.model.ReferralSource;
import com.orthoflow.patient.infrastructure.adapter.persistence.InsurerJpaRepository;
import com.orthoflow.patient.infrastructure.adapter.persistence.ReferralSourceJpaRepository;
import com.orthoflow.patient.infrastructure.adapter.query.PatientDirectoryQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** The patient list, its figures, the duplicate check, and the lists a patient form draws from. */
@Service
@RequiredArgsConstructor
public class PatientDirectoryService {

    private final PatientDirectoryQuery query;
    private final InsurerJpaRepository insurers;
    private final ReferralSourceJpaRepository referralSources;
    private final PracticeZone practiceZone;

    /** Below this, two names only share a letter or two. */
    private static final double SOUNDS_ALIKE = 0.62;
    /** How far behind the closest name another may be and still be meant. */
    private static final double CLOSE_BEHIND = 0.2;

    /** Patients whose name sounds like {@code name}, heard in any language or alphabet, closest first. */
    @Transactional(readOnly = true)
    public List<SoundsLike> soundingLike(UUID practiceId, String name) {
        NameSound.Sound heard = NameSound.of(name);
        record Scored(SoundsLike patient, double score) {
        }
        List<Scored> close = query.names(practiceId).stream()
                .map(p -> new Scored(p, NameSound.likeness(heard, p.firstName(), p.lastName())))
                .filter(s -> s.score() >= SOUNDS_ALIKE)
                .sorted(java.util.Comparator.comparingDouble(Scored::score).reversed()).toList();
        return close.stream().filter(s -> s.score() >= close.get(0).score() - CLOSE_BEHIND).limit(8).map(Scored::patient).toList();
    }

    /** As {@link #soundingLike}, for a name that was typed: when it is some patients' exact name, the others it resembles are not meant. */
    @Transactional(readOnly = true)
    public List<SoundsLike> namesakes(UUID practiceId, String name) {
        List<SoundsLike> close = soundingLike(practiceId, name);
        String typed = words(name);
        List<SoundsLike> exact = close.stream().filter(p -> typed.equals(words(p.firstName() + " " + p.lastName()))
                || typed.equals(words(p.lastName() + " " + p.firstName()))).toList();
        return exact.isEmpty() ? close : exact;
    }

    private static String words(String name) {
        return java.text.Normalizer.normalize(name.toLowerCase(java.util.Locale.ROOT), java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("[^\\p{L}]+", " ").trim();
    }

    @Transactional(readOnly = true)
    public Page<Row> list(PatientDirectoryQuery.Filter filter, String sort, boolean descending, int page, int size) {
        int safeSize = Math.min(Math.max(size, 1), 200);
        int safePage = Math.max(page, 0);
        return new PageImpl<>(query.page(filter, sort, descending, safePage, safeSize),
                PageRequest.of(safePage, safeSize), query.count(filter));
    }

    @Transactional(readOnly = true)
    public Kpis kpis(UUID practiceId) {
        var zone = practiceZone.of(practiceId);
        var today = OffsetDateTime.now().atZoneSameInstant(zone).toLocalDate();
        OffsetDateTime monthStart = today.withDayOfMonth(1).atStartOfDay(zone).toOffsetDateTime();
        OffsetDateTime yearStart = today.withDayOfYear(1).atStartOfDay(zone).toOffsetDateTime();
        return query.kpis(practiceId, monthStart, yearStart, zone);
    }

    @Transactional(readOnly = true)
    public List<DuplicatePair> duplicates(UUID practiceId) {
        return query.duplicates(practiceId, 200);
    }

    // ── Insurers ──
    @Transactional(readOnly = true)
    public List<InsurerResponse> insurers(UUID practiceId, boolean includeInactive) {
        var rows = includeInactive ? insurers.findByPracticeIdOrderByNameAsc(practiceId)
                : insurers.findByPracticeIdAndActiveTrueOrderByNameAsc(practiceId);
        return rows.stream().map(PatientDirectoryService::toResponse).toList();
    }

    @Transactional
    public InsurerResponse createInsurer(UUID practiceId, InsurerRequest r) {
        if (insurers.existsByPracticeIdAndCodeIgnoreCase(practiceId, r.code().trim())) {
            throw new ConflictException("An insurer with code " + r.code() + " already exists");
        }
        return toResponse(insurers.save(Insurer.builder().practiceId(practiceId).code(r.code().trim().toUpperCase())
                .name(r.name().trim()).kind(r.kind() == null ? "PRIVATE" : r.kind()).active(r.active() == null || r.active())
                .formCode(r.formCode() == null || r.formCode().isBlank() ? null : r.formCode()).build()));
    }

    @Transactional
    public InsurerResponse updateInsurer(UUID practiceId, UUID id, InsurerRequest r) {
        Insurer i = insurers.findByIdAndPracticeId(id, practiceId).orElseThrow(() -> new NotFoundException("Insurer not found"));
        i.setName(r.name().trim());
        if (r.kind() != null) i.setKind(r.kind());
        if (r.active() != null) i.setActive(r.active());
        if (r.formCode() != null) i.setFormCode(r.formCode().isBlank() ? null : r.formCode());
        return toResponse(insurers.save(i));
    }

    // ── Referral sources ──
    @Transactional(readOnly = true)
    public List<ReferralSourceResponse> referralSources(UUID practiceId, boolean includeInactive) {
        var rows = includeInactive ? referralSources.findByPracticeIdOrderByDisplayOrderAscNameAsc(practiceId)
                : referralSources.findByPracticeIdAndActiveTrueOrderByDisplayOrderAscNameAsc(practiceId);
        return rows.stream().map(PatientDirectoryService::toResponse).toList();
    }

    @Transactional
    public ReferralSourceResponse createReferralSource(UUID practiceId, ReferralSourceRequest r) {
        if (referralSources.existsByPracticeIdAndNameIgnoreCase(practiceId, r.name().trim())) {
            throw new ConflictException("That referral source already exists");
        }
        return toResponse(referralSources.save(ReferralSource.builder().practiceId(practiceId).name(r.name().trim())
                .active(r.active() == null || r.active()).displayOrder(r.displayOrder() == null ? 0 : r.displayOrder()).build()));
    }

    @Transactional
    public ReferralSourceResponse updateReferralSource(UUID practiceId, UUID id, ReferralSourceRequest r) {
        ReferralSource s = referralSources.findByIdAndPracticeId(id, practiceId).orElseThrow(() -> new NotFoundException("Referral source not found"));
        s.setName(r.name().trim());
        if (r.active() != null) s.setActive(r.active());
        if (r.displayOrder() != null) s.setDisplayOrder(r.displayOrder());
        return toResponse(referralSources.save(s));
    }

    private static InsurerResponse toResponse(Insurer i) {
        return new InsurerResponse(i.getId(), i.getCode(), i.getName(), i.getKind(), i.isActive(), i.getFormCode());
    }

    private static ReferralSourceResponse toResponse(ReferralSource s) {
        return new ReferralSourceResponse(s.getId(), s.getName(), s.isActive(), s.getDisplayOrder());
    }
}
