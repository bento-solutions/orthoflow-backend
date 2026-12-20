package com.orthoflow.consultation.application.service;

import com.orthoflow.common.exception.NotFoundException;
import com.orthoflow.common.exception.ValidationException;
import com.orthoflow.consultation.application.dto.ConsultationLogResponse;
import com.orthoflow.consultation.application.dto.RetranscriptionResponse;
import com.orthoflow.consultation.domain.model.Consultation;
import com.orthoflow.consultation.domain.model.ConsultationTranscriptLine;
import com.orthoflow.consultation.domain.model.ConsultationTranscriptLine.Phase;
import com.orthoflow.consultation.domain.model.ConsultationTranscriptLine.Source;
import com.orthoflow.consultation.domain.repository.ConsultationLineRepository;
import com.orthoflow.consultation.infrastructure.extraction.ConsultationExtractionProperties;
import com.orthoflow.storage.application.service.FileService;
import com.orthoflow.storage.domain.model.StoredFile;
import com.orthoflow.voice.infrastructure.stt.ElevenLabsTranscriptionClient;
import com.orthoflow.voice.infrastructure.stt.RecordingTranscript;
import jakarta.persistence.EntityManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Reads the finished recording as one piece, with who said what, before the end-of-consultation
 * analysis turns it into commands (docs/CONSULTATION.md).
 *
 * <p>A clip is three seconds without context; the recording is the whole conversation, and only it can
 * tell the patient's « la 46 avait une couronne » from the doctor's dictation. The lines heard live
 * are never touched: these sit beside them.
 *
 * <p>Not a transaction: the recogniser takes seconds to a minute, and nothing is written until it has
 * answered.
 */
@Service
@Slf4j
public class ConsultationRetranscriptionService {

    private final ConsultationService consultations;
    private final ConsultationLineRepository lines;
    private final ConsultationExtractionProperties properties;
    private final FileService files;
    private final ElevenLabsTranscriptionClient recogniser;
    private final TransactionTemplate inTransaction;
    private final EntityManager entityManager;

    public ConsultationRetranscriptionService(ConsultationService consultations, ConsultationLineRepository lines,
                                              ConsultationExtractionProperties properties, FileService files,
                                              ElevenLabsTranscriptionClient recogniser, PlatformTransactionManager transactions,
                                              EntityManager entityManager) {
        this.consultations = consultations;
        this.lines = lines;
        this.properties = properties;
        this.files = files;
        this.recogniser = recogniser;
        this.inTransaction = new TransactionTemplate(transactions);
        this.entityManager = entityManager;
    }

    /** Whether the browser should ask: switched on, recordings kept, and a recogniser allowed to have them. */
    public boolean available() {
        return properties.isEnabled() && properties.getRetranscribe().isEnabled() && properties.audioKept()
                && recogniser.isConfigured();
    }

    public RetranscriptionResponse retranscribe(UUID id) {
        consultations.requireEnabled();
        Consultation consultation = consultations.require(id);
        if (!consultation.getStatus().isOpen()) {
            throw new ValidationException("This consultation is closed.");
        }
        if (consultation.getAudioFileId() == null) return RetranscriptionResponse.failed("no-recording");

        // Already read (the analysis was started again): the same answer, without paying for it twice.
        List<ConsultationTranscriptLine> known = lines.findRetranscribed(id);
        if (!known.isEmpty()) return answer(consultation, known);
        if (!available()) return RetranscriptionResponse.failed("retranscribe-off");

        StoredFile file;
        byte[] audio;
        try {
            file = files.require(consultation.getPracticeId(), consultation.getAudioFileId());
            try (InputStream in = files.open(file)) {
                audio = in.readAllBytes();
            }
        } catch (NotFoundException | IOException gone) {
            return RetranscriptionResponse.failed("no-recording");
        }

        RecordingTranscript heard = recogniser.transcribeRecording(audio, file.getOriginalName(), file.getContentType(),
                consultation.getLocale(), properties.getRetranscribe().getModel(), properties.getRetranscribe().getTimeoutMs());
        if (heard.error() != null) {
            log.warn("Consultation {}: the recording could not be read again ({}); the live lines are used", id, heard.error());
            return RetranscriptionResponse.failed(heard.error());
        }

        // It took a while: thrown away meanwhile, nothing of it may be written. Read again from the
        // database on purpose: a web request keeps one persistence context open throughout, which would
        // answer with the consultation as it was before the wait.
        return inTransaction.execute(status -> {
            Consultation fresh = consultations.require(id);
            entityManager.refresh(fresh);
            if (!fresh.getStatus().isOpen() || !file.getId().equals(fresh.getAudioFileId())) {
                return RetranscriptionResponse.failed("no-recording");
            }
            List<ConsultationTranscriptLine> read = toLines(fresh, heard);
            if (read.isEmpty()) return RetranscriptionResponse.failed("nothing-heard");
            lines.replaceRetranscribed(id, read);
            return answer(fresh, read);
        });
    }

    private static List<ConsultationTranscriptLine> toLines(Consultation c, RecordingTranscript heard) {
        List<SpeakerTurns.Turn> turns = SpeakerTurns.cut(heard.words());
        String doctor = SpeakerTurns.doctor(turns);
        OffsetDateTime start = startOf(c);
        OffsetDateTime now = OffsetDateTime.now();
        List<ConsultationTranscriptLine> out = new ArrayList<>();
        for (SpeakerTurns.Turn turn : turns) {
            OffsetDateTime at = start.plus(Duration.ofMillis(Math.round(turn.start() * 1000)));
            boolean examined = c.getExaminationStartedAt() != null && !at.isBefore(c.getExaminationStartedAt());
            out.add(ConsultationTranscriptLine.builder()
                    .consultationId(c.getId())
                    .seq(out.size())
                    .spokenAt(at)
                    .recordedAt(now)
                    .phase(examined ? Phase.EXAMINATION : Phase.INTAKE)
                    .text(turn.text())
                    .source(Source.RETRANSCRIBED)
                    .speaker(SpeakerTurns.roleOf(turn, doctor))
                    .build());
        }
        return out;
    }

    private static OffsetDateTime startOf(Consultation c) {
        return c.getAudioStartedAt() != null ? c.getAudioStartedAt() : c.getStartedAt();
    }

    private static RetranscriptionResponse answer(Consultation c, List<ConsultationTranscriptLine> read) {
        OffsetDateTime from = startOf(c);
        OffsetDateTime until = c.getAudioDurationMs() != null ? from.plus(Duration.ofMillis(c.getAudioDurationMs()))
                : read.get(read.size() - 1).getSpokenAt();
        List<ConsultationLogResponse.Line> out = read.stream().map(ConsultationLogService::toLine).toList();
        return new RetranscriptionResponse(null, from, until, out);
    }
}
