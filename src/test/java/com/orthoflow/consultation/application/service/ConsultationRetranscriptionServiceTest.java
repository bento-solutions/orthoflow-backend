package com.orthoflow.consultation.application.service;

import static com.orthoflow.consultation.application.service.ConsultationFixtures.consultation;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orthoflow.common.exception.ValidationException;
import com.orthoflow.consultation.application.dto.ConsultationLogResponse;
import com.orthoflow.consultation.application.dto.RetranscriptionResponse;
import com.orthoflow.consultation.domain.model.Consultation;
import com.orthoflow.consultation.domain.model.ConsultationStatus;
import com.orthoflow.consultation.infrastructure.extraction.ConsultationExtractionProperties;
import com.orthoflow.storage.application.service.FileService;
import com.orthoflow.storage.domain.model.StoredFile;
import com.orthoflow.voice.infrastructure.stt.ElevenLabsTranscriptionClient;
import com.orthoflow.voice.infrastructure.stt.RecordingTranscript;
import java.io.ByteArrayInputStream;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

/** The recording read again at the end: what is kept of it, and every way it may not happen. */
class ConsultationRetranscriptionServiceTest {

    private final ConsultationFixtures.InMemoryConsultations repo = new ConsultationFixtures.InMemoryConsultations();
    private final ConsultationFixtures.InMemoryLines lines = new ConsultationFixtures.InMemoryLines();
    private final ConsultationExtractionProperties properties = new ConsultationExtractionProperties();
    private final FileService files = mock(FileService.class);
    private final ElevenLabsTranscriptionClient recogniser = mock(ElevenLabsTranscriptionClient.class);
    private ConsultationRetranscriptionService service;
    private Consultation consultation;
    private OffsetDateTime start;

    @BeforeEach
    void setUp() throws Exception {
        properties.setEnabled(true);
        properties.getRetranscribe().setEnabled(true);
        ConsultationService consultations = new ConsultationService(repo, null, null, null, null, null, properties,
                new ObjectMapper(), mock(ConsultationLogService.class), files);
        service = new ConsultationRetranscriptionService(consultations, lines, properties, files, recogniser,
                mock(PlatformTransactionManager.class), mock(EntityManager.class));
        consultation = consultation(ConsultationStatus.EXAMINATION);
        start = OffsetDateTime.now().minusMinutes(5);
        consultation.setAudioFileId(UUID.randomUUID());
        consultation.setAudioStartedAt(start);
        consultation.setAudioDurationMs(73_000L);
        consultation.setExaminationStartedAt(start.plusSeconds(20));
        repo.save(consultation);
        StoredFile file = StoredFile.builder().id(consultation.getAudioFileId()).contentType("audio/webm").originalName("c.webm").build();
        when(files.require(any(), eq(consultation.getAudioFileId()))).thenReturn(file);
        when(files.open(file)).thenAnswer(call -> new ByteArrayInputStream(new byte[] {1, 2, 3}));
        when(recogniser.isConfigured()).thenReturn(true);
        heard(new RecordingTranscript(SpeakerTurnsTest.recorded("consultation-3-voices-clean.json"), null));
    }

    private void heard(RecordingTranscript transcript) {
        when(recogniser.transcribeRecording(any(), any(), any(), any(), any(), anyInt())).thenReturn(transcript);
    }

    @Test
    void everySentenceIsKeptWithItsTimeItsVoiceAndItsPhase() {
        RetranscriptionResponse answer = service.retranscribe(consultation.getId());

        assertThat(answer.error()).isNull();
        assertThat(answer.from()).isEqualTo(start);
        assertThat(answer.until()).isEqualTo(start.plusSeconds(73));
        ConsultationLogResponse.Line caries = answer.lines().stream().filter(l -> l.text().contains("36, carie")).findFirst().orElseThrow();
        assertThat(caries.speaker()).isEqualTo("DOCTOR");
        assertThat(caries.phase()).isEqualTo("EXAMINATION");
        assertThat(caries.at()).isBetween(start.plusSeconds(19), start.plusSeconds(24));
        assertThat(answer.lines().get(0).phase()).isEqualTo("INTAKE");
        assertThat(answer.lines()).filteredOn(l -> l.text().contains("46")).extracting(ConsultationLogResponse.Line::speaker).containsOnly("OTHER");
        assertThat(lines.findRetranscribed(consultation.getId())).hasSize(answer.lines().size());
        assertThat(lines.findByConsultation(consultation.getId())).isEmpty();
    }

    @Test
    void askedAgainItAnswersWithoutPayingTwice() {
        RetranscriptionResponse first = service.retranscribe(consultation.getId());
        RetranscriptionResponse second = service.retranscribe(consultation.getId());

        assertThat(second.lines()).isEqualTo(first.lines());
        verify(recogniser, times(1)).transcribeRecording(any(), any(), any(), any(), any(), anyInt());
    }

    @Test
    void aFailureIsAnAnswerNotAnErrorAndStoresNothing() {
        heard(new RecordingTranscript(List.of(), "stt-timeout"));
        assertThat(service.retranscribe(consultation.getId()).error()).isEqualTo("stt-timeout");
        heard(new RecordingTranscript(List.of(), null));
        assertThat(service.retranscribe(consultation.getId()).error()).isEqualTo("nothing-heard");
        assertThat(lines.rows).isEmpty();
    }

    @Test
    void nothingLeavesTheServerWhenItIsOffOrTheRecordingIsNotKept() {
        properties.getRetranscribe().setEnabled(false);
        assertThat(service.available()).isFalse();
        assertThat(service.retranscribe(consultation.getId()).error()).isEqualTo("retranscribe-off");

        properties.getRetranscribe().setEnabled(true);
        when(recogniser.isConfigured()).thenReturn(false);
        assertThat(service.retranscribe(consultation.getId()).error()).isEqualTo("retranscribe-off");

        consultation.setAudioFileId(null);
        assertThat(service.retranscribe(consultation.getId()).error()).isEqualTo("no-recording");
        verify(recogniser, never()).transcribeRecording(any(), any(), any(), any(), any(), anyInt());
    }

    @Test
    void aConsultationThrownAwayMeanwhileGetsNothingWritten() {
        when(recogniser.transcribeRecording(any(), any(), any(), any(), any(), anyInt())).thenAnswer(call -> {
            consultation.setStatus(ConsultationStatus.ABANDONED);
            return new RecordingTranscript(SpeakerTurnsTest.recorded("consultation-3-voices-clean.json"), null);
        });

        assertThat(service.retranscribe(consultation.getId()).error()).isEqualTo("no-recording");
        assertThat(lines.rows).isEmpty();
        assertThatThrownBy(() -> service.retranscribe(consultation.getId())).isInstanceOf(ValidationException.class);
    }
}
