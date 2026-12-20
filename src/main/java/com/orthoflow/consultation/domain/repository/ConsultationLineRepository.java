package com.orthoflow.consultation.domain.repository;

import com.orthoflow.consultation.domain.model.ConsultationTranscriptLine;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public interface ConsultationLineRepository {
    void saveAll(Collection<ConsultationTranscriptLine> lines);

    /** The lines heard while recording, in the order they were said. */
    List<ConsultationTranscriptLine> findByConsultation(UUID consultationId);

    /** The sentences read from the finished recording, in order; empty when it was not read again. */
    List<ConsultationTranscriptLine> findRetranscribed(UUID consultationId);

    /** Stores the sentences read from the recording in place of any read before. */
    void replaceRetranscribed(UUID consultationId, Collection<ConsultationTranscriptLine> lines);

    /** The sequence numbers of the live lines already stored, so a resent line is not stored twice. */
    Set<Integer> seqsOf(UUID consultationId);

    /** Every line, live and retranscribed. */
    void deleteByConsultation(UUID consultationId);
}
