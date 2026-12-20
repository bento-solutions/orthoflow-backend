package com.orthoflow.consultation.application.service;

import com.orthoflow.consultation.domain.model.Consultation;
import com.orthoflow.consultation.domain.model.ConsultationStatus;
import com.orthoflow.consultation.domain.model.ConsultationTranscriptLine;
import com.orthoflow.consultation.domain.model.ConsultationTranscriptLine.Source;
import com.orthoflow.consultation.domain.repository.ConsultationLineRepository;
import com.orthoflow.consultation.domain.repository.ConsultationRepository;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Shared test doubles for the consultation services. */
final class ConsultationFixtures {

    private ConsultationFixtures() {
    }

    static final UUID PATIENT = UUID.randomUUID();
    static final UUID ACTOR = UUID.randomUUID();
    static final UUID VOICE_SESSION = UUID.randomUUID();

    /** A repository that keeps rows in memory and counts writes. */
    static final class InMemoryConsultations implements ConsultationRepository {
        final Map<UUID, Consultation> rows = new LinkedHashMap<>();
        final List<ConsultationStatus> savedStatuses = new ArrayList<>();
        int saves;

        @Override
        public Consultation save(Consultation consultation) {
            if (consultation.getId() == null) consultation.prePersist();
            saves++;
            savedStatuses.add(consultation.getStatus());
            rows.put(consultation.getId(), consultation);
            return consultation;
        }

        @Override
        public Optional<Consultation> findById(UUID id) {
            return Optional.ofNullable(rows.get(id));
        }

        @Override
        public List<Consultation> findByPatient(UUID patientId) {
            return rows.values().stream().filter(c -> c.getPatientId().equals(patientId)).toList();
        }

        @Override
        public Optional<Consultation> findOpenByPatient(UUID patientId) {
            return findByPatient(patientId).stream().filter(c -> c.getStatus().isOpen()).findFirst();
        }

        @Override
        public boolean saveReviewState(UUID id, String reviewState) {
            Consultation c = rows.get(id);
            if (c == null || !c.getStatus().isOpen()) return false;
            c.setReviewState(reviewState);
            c.touch();
            return true;
        }

        @Override
        public List<Consultation> findIdleOpen(OffsetDateTime before) {
            return rows.values().stream()
                    .filter(c -> c.getStatus().isOpen())
                    .filter(c -> (c.getLastActivityAt() != null ? c.getLastActivityAt() : c.getStartedAt()).isBefore(before))
                    .toList();
        }
    }

    /** Lines in memory, live and read again. */
    static final class InMemoryLines implements ConsultationLineRepository {
        final List<ConsultationTranscriptLine> rows = new ArrayList<>();

        @Override
        public void saveAll(Collection<ConsultationTranscriptLine> toSave) {
            rows.addAll(toSave);
            rows.sort(Comparator.comparingInt(ConsultationTranscriptLine::getSeq));
        }

        private List<ConsultationTranscriptLine> of(UUID consultationId, Source source) {
            return rows.stream().filter(l -> l.getConsultationId().equals(consultationId) && l.getSource() == source).toList();
        }

        @Override
        public List<ConsultationTranscriptLine> findByConsultation(UUID consultationId) {
            return of(consultationId, Source.LIVE);
        }

        @Override
        public List<ConsultationTranscriptLine> findRetranscribed(UUID consultationId) {
            return of(consultationId, Source.RETRANSCRIBED);
        }

        @Override
        public void replaceRetranscribed(UUID consultationId, Collection<ConsultationTranscriptLine> lines) {
            rows.removeAll(findRetranscribed(consultationId));
            saveAll(lines);
        }

        @Override
        public Set<Integer> seqsOf(UUID consultationId) {
            Set<Integer> seqs = new HashSet<>();
            findByConsultation(consultationId).forEach(l -> seqs.add(l.getSeq()));
            return seqs;
        }

        @Override
        public void deleteByConsultation(UUID consultationId) {
            rows.removeIf(l -> l.getConsultationId().equals(consultationId));
        }
    }

    static Consultation consultation(ConsultationStatus status) {
        Consultation c = Consultation.builder()
                .patientId(PATIENT)
                .actorId(ACTOR)
                .voiceSessionId(VOICE_SESSION)
                .status(status)
                .locale("fr-MA")
                .patientInformedAt(OffsetDateTime.now())
                .transcript("")
                .build();
        c.prePersist();
        return c;
    }
}
