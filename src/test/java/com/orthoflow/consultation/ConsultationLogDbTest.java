package com.orthoflow.consultation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.orthoflow.consultation.application.dto.ConsultationLogResponse;
import com.orthoflow.consultation.application.dto.ConsultationResponse;
import com.orthoflow.consultation.application.dto.StartConsultationRequest;
import com.orthoflow.consultation.application.dto.TranscriptRequest;
import com.orthoflow.consultation.application.service.ConsultationLogService;
import com.orthoflow.consultation.application.service.ConsultationService;
import com.orthoflow.consultation.domain.model.ConsultationTranscriptLine;
import com.orthoflow.consultation.domain.repository.ConsultationLineRepository;
import com.orthoflow.consultation.application.service.ConsultationRetranscriptionService;
import com.orthoflow.consultation.infrastructure.extraction.ConsultationExtractionProperties;
import com.orthoflow.storage.application.service.FileService;
import com.orthoflow.storage.domain.model.StoredFile;
import com.orthoflow.testsupport.PostgresTestSupport;
import com.orthoflow.testsupport.SpringDbTest;
import com.orthoflow.voice.infrastructure.stt.ElevenLabsTranscriptionClient;
import com.orthoflow.voice.infrastructure.stt.RecordingTranscript;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.io.ByteArrayInputStream;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The consultation log against the real schema: the migration, the entity's
 * mapping ({@code ddl-auto: validate}), the tenant column, and the erasure that
 * has to leave nothing behind when a consultation is thrown away.
 */
@TestPropertySource(properties = "orthoflow.consultation.enabled=true")
class ConsultationLogDbTest extends SpringDbTest {

    @Autowired
    private ConsultationService consultations;
    @Autowired
    private ConsultationLogService logs;
    @Autowired
    private ConsultationLineRepository lines;
    @Autowired
    private PlatformTransactionManager transactions;
    @Autowired
    private EntityManagerFactory entityManagers;
    @Autowired
    private EntityManager entityManager;

    private JdbcTemplate jdbc;
    private UUID practice;
    private UUID user;
    private UUID patient;

    @BeforeEach
    void setUp() {
        jdbc = PostgresTestSupport.jdbc();
        practice = PostgresTestSupport.newPractice(jdbc);
        user = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, email, password_hash, first_name, last_name, role, practice_id) VALUES (?, ?, 'x', 'Nabil', 'Farrak', 'DOCTOR', ?)",
                user, user + "@x.ma", practice);
        signInAs(user, practice);
        patient = PostgresTestSupport.patient(jdbc, practice, "Mohamed", "El Adawy", "1995-03-01", null, null);
    }

    private ConsultationResponse started() {
        StartConsultationRequest request = new StartConsultationRequest();
        request.setPatientId(patient);
        request.setLocale("fr-MA");
        request.setPatientInformed(true);
        return consultations.start(request, user);
    }

    private static TranscriptRequest.Line line(int seq, OffsetDateTime at, String text, String phase) {
        TranscriptRequest.Line line = new TranscriptRequest.Line();
        line.setSeq(seq);
        line.setAt(at);
        line.setText(text);
        line.setPhase(phase);
        return line;
    }

    @Test
    void theLinesComeBackInOrderWithTheirTimesAndAreNotDuplicatedByAResend() {
        ConsultationResponse c = started();
        // Postgres keeps microseconds and rounds the rest; a Linux clock gives nanoseconds. Send
        // a time Postgres stores as it is, so the check does not depend on which way it rounds.
        OffsetDateTime t = c.startedAt().plusSeconds(5).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        List<TranscriptRequest.Line> sent = List.of(
                line(0, t, "Bonjour docteur", "INTAKE"),
                line(1, t.plusSeconds(12), "Dent 16, carie", "EXAMINATION"));

        logs.record(c.id(), sent);
        logs.record(c.id(), sent);

        ConsultationLogResponse log = logs.log(c.id());
        assertThat(log.lines()).extracting(ConsultationLogResponse.Line::text)
                .containsExactly("Bonjour docteur", "Dent 16, carie");
        assertThat(log.lines()).extracting(ConsultationLogResponse.Line::phase).containsExactly("INTAKE", "EXAMINATION");
        assertThat(log.lines().get(1).at().toInstant()).isEqualTo(t.plusSeconds(12).toInstant());
        assertThat(jdbc.queryForObject("SELECT practice_id FROM consultation_transcript_lines WHERE consultation_id = ? AND seq = 0",
                UUID.class, c.id())).isEqualTo(practice);
    }

    @Test
    void eachLineKeepsItsVerdictAndALateVerdictFillsItInOnce() {
        ConsultationResponse c = started();
        OffsetDateTime t = c.startedAt().plusSeconds(5);
        TranscriptRequest.Line acted = line(0, t, "Dent 16, carie", "EXAMINATION");
        acted.setVerdict("acted");
        acted.setLatencyMs(420);
        TranscriptRequest.Line heard = line(1, t.plusSeconds(4), "Oui docteur", "EXAMINATION");
        logs.record(c.id(), List.of(acted, heard));

        TranscriptRequest.Line late = line(1, t.plusSeconds(4), "Oui docteur", "EXAMINATION");
        late.setVerdict("heard");
        logs.record(c.id(), List.of(late));
        TranscriptRequest.Line rewrite = line(0, t, "Dent 16, carie", "EXAMINATION");
        rewrite.setVerdict("unsure");
        logs.record(c.id(), List.of(rewrite));

        List<ConsultationLogResponse.Line> lines = logs.log(c.id()).lines();
        assertThat(lines).extracting(ConsultationLogResponse.Line::verdict).containsExactly("acted", "heard");
        assertThat(lines.get(0).latencyMs()).isEqualTo(420);
    }

    private ConsultationTranscriptLine again(UUID consultation, int seq, String text) {
        return ConsultationTranscriptLine.builder().consultationId(consultation).seq(seq).spokenAt(OffsetDateTime.now())
                .recordedAt(OffsetDateTime.now()).phase(ConsultationTranscriptLine.Phase.EXAMINATION).text(text)
                .source(ConsultationTranscriptLine.Source.RETRANSCRIBED).speaker(ConsultationTranscriptLine.Speaker.DOCTOR).build();
    }

    @Test
    void theSentencesReadAgainSitBesideTheLiveOnesAndAreErasedWithThem() {
        ConsultationResponse c = started();
        logs.record(c.id(), List.of(line(0, null, "dans seize qui rit", "EXAMINATION")));

        lines.replaceRetranscribed(c.id(), List.of(again(c.id(), 0, "Dent 16"), again(c.id(), 1, "carie")));
        lines.replaceRetranscribed(c.id(), List.of(again(c.id(), 0, "Dent 16, carie")));
        // The browser resends its line: the other 0 must not hide it, nor be taken for it.
        logs.record(c.id(), List.of(line(0, null, "dans seize qui rit", "EXAMINATION"), line(1, null, "Merci", "EXAMINATION")));

        ConsultationLogResponse log = logs.log(c.id());
        assertThat(log.lines()).extracting(ConsultationLogResponse.Line::text).containsExactly("dans seize qui rit", "Merci");
        assertThat(log.retranscribed()).extracting(ConsultationLogResponse.Line::text).containsExactly("Dent 16, carie");
        assertThat(log.retranscribed()).extracting(ConsultationLogResponse.Line::speaker).containsExactly("DOCTOR");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM consultation_transcript_lines WHERE consultation_id = ? AND practice_id = ?",
                Integer.class, c.id(), practice)).isEqualTo(3);

        consultations.abandon(c.id());

        assertThat(count(c.id())).isZero();
    }

    /** As a web request runs it: one persistence context open for the whole call, which remembers the consultation. */
    @Test
    void aConsultationDiscardedWhileItsRecordingIsReadGetsNothingWritten() {
        ConsultationResponse c = started();
        UUID file = UUID.randomUUID();
        jdbc.update("INSERT INTO files (id, practice_id, owner_type, owner_id, original_name, storage_key, content_type, size_bytes, sha256) "
                + "VALUES (?, ?, 'CONSULTATION_AUDIO', ?, 'c.webm', ?, 'audio/webm', 3, 'x')", file, practice, c.id(), "k/" + file);
        jdbc.update("UPDATE consultations SET audio_file_id = ? WHERE id = ?", file, c.id());
        FileService files = mock(FileService.class);
        when(files.require(any(), any())).thenReturn(StoredFile.builder().id(file).contentType("audio/webm").originalName("c.webm").build());
        when(files.open(any())).thenReturn(new ByteArrayInputStream(new byte[] {1}));
        ElevenLabsTranscriptionClient recogniser = mock(ElevenLabsTranscriptionClient.class);
        when(recogniser.isConfigured()).thenReturn(true);
        when(recogniser.transcribeRecording(any(), any(), any(), any(), any(), anyInt())).thenAnswer(call -> {
            jdbc.update("UPDATE consultations SET status = 'ABANDONED' WHERE id = ?", c.id());
            return new RecordingTranscript(List.of(new RecordingTranscript.Word("Bonjour", 0, 1, "speaker_0")), null);
        });
        ConsultationExtractionProperties on = new ConsultationExtractionProperties();
        on.setEnabled(true);
        on.getRetranscribe().setEnabled(true);
        var service = new ConsultationRetranscriptionService(consultations, lines, on, files, recogniser, transactions, entityManager);

        EntityManagerHolder request = new EntityManagerHolder(entityManagers.createEntityManager());
        TransactionSynchronizationManager.bindResource(entityManagers, request);
        try {
            assertThat(service.retranscribe(c.id()).error()).isEqualTo("no-recording");
        } finally {
            TransactionSynchronizationManager.unbindResource(entityManagers);
            request.getEntityManager().close();
        }
        assertThat(count(c.id())).isZero();
    }

    @Test
    void discardingAConsultationLeavesNoLineBehind() {
        ConsultationResponse c = started();
        logs.record(c.id(), List.of(line(0, null, "à ne pas garder", null)));
        assertThat(count(c.id())).isEqualTo(1);

        consultations.abandon(c.id());

        assertThat(count(c.id())).isZero();
    }

    @Test
    void erasingThePatientTakesTheLogWithIt() {
        ConsultationResponse c = started();
        logs.record(c.id(), List.of(line(0, null, "dossier", null)));

        jdbc.update("DELETE FROM voice_command_audit WHERE patient_id = ?", patient);
        jdbc.update("DELETE FROM patients WHERE id = ?", patient);

        assertThat(count(c.id())).isZero();
    }

    private int count(UUID consultation) {
        return jdbc.queryForObject("SELECT count(*) FROM consultation_transcript_lines WHERE consultation_id = ?",
                Integer.class, consultation);
    }
}
