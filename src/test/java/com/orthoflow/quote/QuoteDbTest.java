package com.orthoflow.quote;

import com.orthoflow.billing.application.dto.CreateInvoiceRequest;
import com.orthoflow.billing.application.dto.InvoiceLineRequest;
import com.orthoflow.billing.application.service.BillingService;
import com.orthoflow.common.exception.ConflictException;
import com.orthoflow.common.exception.NotFoundException;
import com.orthoflow.quote.application.QuotePdfService;
import com.orthoflow.quote.application.QuoteService;
import com.orthoflow.quote.application.dto.QuoteDtos.*;
import com.orthoflow.quote.domain.model.QuoteStatus;
import com.orthoflow.testsupport.PostgresTestSupport;
import com.orthoflow.testsupport.SpringDbTest;
import com.orthoflow.treatment.application.dto.TreatmentRequest;
import com.orthoflow.treatment.application.service.PatientTreatmentService;
import com.orthoflow.treatment.application.service.TreatmentService;
import com.orthoflow.treatment.domain.model.PatientTreatmentStatus;
import com.orthoflow.treatment.domain.model.Treatment;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A devis from start to cash against the real schema: written from the catalogue, handed over,
 * accepted line by line (each accepted act lands in the patient's plan), then invoiced, with the
 * devis keeping track of what is billed. Another clinic sees none of it.
 */
class QuoteDbTest extends SpringDbTest {

    @Autowired private QuoteService quotes;
    @Autowired private QuotePdfService pdf;
    @Autowired private TreatmentService treatments;
    @Autowired private PatientTreatmentService patientTreatments;
    @Autowired private BillingService billing;

    @Test
    void aDevisIsWrittenAcceptedInPartBecomesThePlanAndIsInvoiced() throws Exception {
        JdbcTemplate jdbc = PostgresTestSupport.jdbc();
        UUID practice = PostgresTestSupport.newPractice(jdbc);
        jdbc.update("UPDATE practices SET quote_validity_days = 60 WHERE id = ?", practice);
        UUID patient = PostgresTestSupport.patient(jdbc, practice, "Yasmine", "Alaoui", "1995-05-05", "0611111111", null);
        UUID admin = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, email, password_hash, first_name, last_name, role, practice_id) VALUES (?, ?, 'x', 'A', 'B', 'ADMIN', ?)",
                admin, admin + "@x.ma", practice);
        signInAs(admin, practice);
        Treatment crown = treatments.saveTreatment(treatment("CC", "Couronne céramique", "D629", "4000"), null);
        Treatment implant = treatments.saveTreatment(treatment("IMP", "Implant", null, "9000"), null);

        View draft = quotes.create(practice, admin, new SaveRequest(patient, null, null, "Réhabilitation secteur 1",
                null, null, null, List.of(
                        new LineRequest(crown.getId(), null, null, null, "16", null, null, null),
                        new LineRequest(implant.getId(), null, null, null, "14", null, null, new BigDecimal("10")),
                        new LineRequest(null, null, null, "Détartrage", null, null, new BigDecimal("300"), null))));

        LocalDate today = LocalDate.now(ZoneId.of("Africa/Casablanca"));
        assertThat(draft.quoteNumber()).isEqualTo("DEV-" + today.getYear() + "-00001");
        assertThat(draft.status()).isEqualTo(QuoteStatus.DRAFT);
        assertThat(draft.validUntil()).isEqualTo(today.plusDays(60));
        assertThat(draft.lines()).extracting(LineView::label).containsExactly("Couronne céramique", "Implant", "Détartrage");
        assertThat(draft.lines().get(0).actCode()).isEqualTo("D629");
        assertThat(draft.lines().get(1).actCode()).isEqualTo("IMP");
        assertThat(draft.subtotal()).isEqualByComparingTo("13300");
        assertThat(draft.discountAmount()).isEqualByComparingTo("900");
        assertThat(draft.total()).isEqualByComparingTo("12400");
        assertThat(draft.patientName()).isEqualTo("Yasmine Alaoui");

        View handed = quotes.issue(practice, draft.id());
        assertThat(handed.status()).isEqualTo(QuoteStatus.SENT);
        assertThat(handed.sentAt()).isNotNull();

        try (var document = org.apache.pdfbox.Loader.loadPDF(pdf.render(draft.id(), "fr").bytes())) {
            String text = new PDFTextStripper().getText(document);
            assertThat(text).contains("DEVIS").contains(draft.quoteNumber()).contains("Yasmine Alaoui")
                    .contains("Couronne céramique").contains("Bon pour accord").contains("12 400,00");
        }

        // The patient takes the crown and the scaling, not the implant.
        UUID crownLine = draft.lines().get(0).id();
        UUID scalingLine = draft.lines().get(2).id();
        View accepted = quotes.accept(practice, admin, draft.id(), new AcceptRequest(List.of(crownLine, scalingLine), null));
        assertThat(accepted.status()).isEqualTo(QuoteStatus.ACCEPTED);
        assertThat(accepted.acceptedTotal()).isEqualByComparingTo("4300");
        assertThat(accepted.lines()).extracting(LineView::accepted).containsExactly(true, false, true);
        // The crown is now planned in the patient's file; a free line has no catalogue treatment to plan.
        UUID planned = accepted.lines().get(0).patientTreatmentId();
        assertThat(planned).isNotNull();
        assertThat(accepted.lines().get(2).patientTreatmentId()).isNull();
        assertThat(patientTreatments.getTreatmentsByPatient(patient)).singleElement().satisfies(pt -> {
            assertThat(pt.getId()).isEqualTo(planned);
            assertThat(pt.getStatus()).isEqualTo(PatientTreatmentStatus.PLANNED);
            assertThat(pt.getTeeth()).isEqualTo("16");
            assertThat(pt.getNotes()).contains(draft.quoteNumber());
        });
        assertThatThrownBy(() -> quotes.update(practice, draft.id(), new SaveRequest(patient, null, null, null, null, null, null,
                List.of(new LineRequest(crown.getId(), null, null, null, "16", null, null, null)))))
                .isInstanceOf(ConflictException.class);

        // The implant was refused: it cannot be billed. The crown is.
        assertThatThrownBy(() -> quotes.invoice(admin, draft.id(), new InvoiceRequest(List.of(draft.lines().get(1).id()), invoice(patient, "D629", 4000))))
                .isInstanceOf(ConflictException.class);
        var invoice = quotes.invoice(admin, draft.id(), new InvoiceRequest(List.of(crownLine), invoice(patient, "D629", 4000)));
        assertThat(invoice.getTotal()).isEqualByComparingTo("4000");
        View afterInvoice = quotes.get(practice, draft.id());
        assertThat(afterInvoice.invoicedTotal()).isEqualByComparingTo("4000");
        assertThat(afterInvoice.lines().get(0).invoiceId()).isEqualTo(invoice.getId());
        // Billed once only, and a devis with an invoice is not cancelled under it.
        assertThatThrownBy(() -> quotes.invoice(admin, draft.id(), new InvoiceRequest(List.of(crownLine), invoice(patient, "D629", 4000))))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> quotes.cancel(practice, draft.id())).isInstanceOf(ConflictException.class);

        assertThat(quotes.list(practice, patient)).extracting(View::id).containsExactly(draft.id());

        // Another clinic reads none of it.
        signInTo(PostgresTestSupport.newPractice(jdbc));
        assertThatThrownBy(() -> quotes.get(practice, draft.id())).isInstanceOf(NotFoundException.class);
    }

    @Test
    void aDraftIsDeletedARefusedDevisIsClosedAndAnOldOneReadsAsExpired() {
        JdbcTemplate jdbc = PostgresTestSupport.jdbc();
        UUID practice = PostgresTestSupport.newPractice(jdbc);
        UUID patient = PostgresTestSupport.patient(jdbc, practice, "Omar", "Bennis", "1990-01-01", "0622222222", null);
        UUID admin = UUID.randomUUID();
        signInAs(admin, practice);

        List<LineRequest> one = List.of(new LineRequest(null, null, "D10", "Consultation", null, null, new BigDecimal("250"), null));
        View draft = quotes.create(practice, admin, new SaveRequest(patient, null, null, null, null, null, null, one));
        quotes.delete(draft.id());
        assertThat(quotes.list(practice, patient)).isEmpty();

        View refused = quotes.create(practice, admin, new SaveRequest(patient, null, null, null, null, null, null, one));
        quotes.issue(practice, refused.id());
        assertThat(quotes.refuse(practice, refused.id()).status()).isEqualTo(QuoteStatus.REFUSED);
        assertThatThrownBy(() -> quotes.accept(practice, admin, refused.id(), new AcceptRequest(List.of(refused.lines().get(0).id()), null)))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> quotes.delete(refused.id())).isInstanceOf(ConflictException.class);

        View old = quotes.create(practice, admin, new SaveRequest(patient, null, null, null, null, null, null, one));
        jdbc.update("UPDATE quotes SET issue_date = current_date - 120, valid_until = current_date - 30, status = 'SENT' WHERE id = ?", old.id());
        assertThat(quotes.get(practice, old.id()).expired()).isTrue();
        assertThat(quotes.get(practice, refused.id()).expired()).isFalse();
    }

    @Test
    void aDevisMadeFromThePlanPricesThePlannedTreatmentsInsteadOfPlanningThemTwice() {
        JdbcTemplate jdbc = PostgresTestSupport.jdbc();
        UUID practice = PostgresTestSupport.newPractice(jdbc);
        UUID patient = PostgresTestSupport.patient(jdbc, practice, "Nadia", "Tazi", "1985-02-02", "0633333333", null);
        UUID other = PostgresTestSupport.patient(jdbc, practice, "Karim", "Idrissi", "1979-07-07", "0644444444", null);
        UUID admin = UUID.randomUUID();
        signInAs(admin, practice);
        Treatment crown = treatments.saveTreatment(treatment("CC", "Couronne", "D629", "4000"), null);
        var request = new com.orthoflow.treatment.application.dto.PatientTreatmentRequest();
        request.setTreatmentId(crown.getId());
        request.setTeeth("36");
        request.setStatus(PatientTreatmentStatus.PLANNED);
        request.setConsumables(List.of());
        UUID planned = patientTreatments.createPatientTreatment(patient, request, admin).getId();

        View quote = quotes.create(practice, admin, new SaveRequest(patient, null, null, null, null, null, null,
                List.of(new LineRequest(crown.getId(), planned, null, null, "36", null, null, null))));
        assertThat(quote.lines().get(0).patientTreatmentId()).isEqualTo(planned);
        quotes.accept(practice, admin, quote.id(), new AcceptRequest(List.of(quote.lines().get(0).id()), true));
        assertThat(patientTreatments.getTreatmentsByPatient(patient)).extracting(t -> t.getId()).containsExactly(planned);

        // Another patient's treatment cannot be priced on this devis.
        assertThatThrownBy(() -> quotes.create(practice, admin, new SaveRequest(other, null, null, null, null, null, null,
                List.of(new LineRequest(crown.getId(), planned, null, null, "36", null, null, null)))))
                .isInstanceOf(com.orthoflow.common.exception.ValidationException.class);
    }

    @Test
    void aPrivateDevisIsReadOnlyByItsAuthorAndTheAdmins() {
        JdbcTemplate jdbc = PostgresTestSupport.jdbc();
        UUID practice = PostgresTestSupport.newPractice(jdbc);
        UUID patient = PostgresTestSupport.patient(jdbc, practice, "Salma", "Chraibi", "1992-03-03", "0655555555", null);
        UUID author = UUID.randomUUID();
        UUID colleague = UUID.randomUUID();
        UUID assistant = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        List<LineRequest> one = List.of(new LineRequest(null, null, "D10", "Consultation", null, null, new BigDecimal("250"), null));

        signInWithRole(author, "DOCTOR", practice);
        View open = quotes.create(practice, author, new SaveRequest(patient, null, null, "Ouvert", null, null, null, one));
        View hidden = quotes.create(practice, author, new SaveRequest(patient, null, null, "Privé", null, null, null, one));
        assertThat(hidden.privateToAuthor()).isFalse();
        assertThat(hidden.canSetPrivate()).isTrue();
        assertThat(quotes.setPrivate(practice, hidden.id(), true).privateToAuthor()).isTrue();
        // Its author still reads it everywhere, and can print it.
        assertThat(quotes.list(practice, patient)).extracting(View::id).containsExactlyInAnyOrder(open.id(), hidden.id());
        assertThat(quotes.list(practice, null)).extracting(View::id).contains(hidden.id());
        assertThat(quotes.get(practice, hidden.id()).privateToAuthor()).isTrue();
        assertThat(pdf.render(hidden.id(), "fr").bytes()).isNotEmpty();

        // Another doctor and an assistant see it nowhere and can do nothing to it.
        for (var other : List.of(new Object[]{colleague, "DOCTOR"}, new Object[]{assistant, "ASSISTANT"})) {
            signInWithRole((UUID) other[0], (String) other[1], practice);
            assertThat(quotes.list(practice, patient)).extracting(View::id).containsExactly(open.id());
            assertThat(quotes.list(practice, null)).extracting(View::id).contains(open.id()).doesNotContain(hidden.id());
            assertThatThrownBy(() -> quotes.get(practice, hidden.id())).isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> pdf.render(hidden.id(), "fr")).isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> quotes.setPrivate(practice, hidden.id(), false)).isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> quotes.issue(practice, hidden.id())).isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> quotes.cancel(practice, hidden.id())).isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> quotes.delete(hidden.id())).isInstanceOf(NotFoundException.class);
            // Nor do they hide a colleague's open devis.
            assertThat(quotes.get(practice, open.id()).canSetPrivate()).isFalse();
            assertThatThrownBy(() -> quotes.setPrivate(practice, open.id(), true))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        }

        // An admin reads it, and can show it to everyone again.
        signInWithRole(admin, "ADMIN", practice);
        assertThat(quotes.list(practice, patient)).extracting(View::id).containsExactlyInAnyOrder(open.id(), hidden.id());
        assertThat(quotes.get(practice, hidden.id()).canSetPrivate()).isTrue();
        assertThat(quotes.setPrivate(practice, hidden.id(), false).privateToAuthor()).isFalse();
        signInWithRole(colleague, "DOCTOR", practice);
        assertThat(quotes.get(practice, hidden.id()).id()).isEqualTo(hidden.id());
    }

    private static void signInWithRole(UUID userId, String role, UUID practice) {
        var user = new com.orthoflow.common.security.AuthenticatedUser(userId, "test@example.com", role, practice);
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(user, null, List.of()));
    }

    private static CreateInvoiceRequest invoice(UUID patient, String code, int price) {
        InvoiceLineRequest line = new InvoiceLineRequest();
        line.setActCode(code);
        line.setLabel("Couronne céramique (dent 16)");
        line.setQuantity(BigDecimal.ONE);
        line.setUnitPrice(BigDecimal.valueOf(price));
        line.setDiscountPct(BigDecimal.ZERO);
        line.setSortOrder(0);
        CreateInvoiceRequest r = new CreateInvoiceRequest();
        r.setPatientId(patient);
        r.setCurrency("MAD");
        r.setRegionCode("MA");
        r.setLines(List.of(line));
        return r;
    }

    private static TreatmentRequest treatment(String code, String name, String actCode, String price) {
        TreatmentRequest r = new TreatmentRequest();
        r.setName(name);
        r.setCode(code);
        r.setBasePrice(new BigDecimal(price));
        r.setActCode(actCode);
        return r;
    }
}
