package com.orthoflow.billing;

import com.orthoflow.billing.application.dto.InvoiceResponse;
import com.orthoflow.billing.application.service.BillingService;
import com.orthoflow.billing.domain.model.InvoiceMoneyState;
import com.orthoflow.testsupport.PostgresTestSupport;
import com.orthoflow.testsupport.SpringDbTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The totals and the search cover every invoice of the clinic, not the newest page (UX audit C1). */
class InvoiceRegisterDbTest extends SpringDbTest {

    private static final PageRequest FIRST = PageRequest.of(0, 50, Sort.by(Sort.Direction.DESC, "issueDate"));

    @Autowired
    private BillingService billing;

    private final JdbcTemplate jdbc = PostgresTestSupport.jdbc();
    private UUID practice;
    private UUID admin;
    private UUID patient;

    @BeforeEach
    void clinic() {
        practice = PostgresTestSupport.newPractice(jdbc);
        patient = PostgresTestSupport.patient(jdbc, practice, "Yasmine", "Alaoui", "1995-05-05", "0611111111", null);
        admin = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, email, password_hash, first_name, last_name, role, practice_id) VALUES (?, ?, 'x', 'A', 'B', 'ADMIN', ?)",
                admin, admin + "@x.ma", practice);
        signInAs(admin, practice);
    }

    private static String tag(UUID clinic) {
        return clinic.toString().substring(0, 8);
    }

    private UUID invoice(UUID clinic, UUID who, String number, String status, int total, int paid, LocalDate issued, LocalDate due) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO invoices (id, practice_id, patient_id, invoice_number, status, currency, subtotal, tax_amount, total, region_code, issue_date, due_date, created_by) "
                + "VALUES (?, ?, ?, ?, ?, 'MAD', ?, 0, ?, 'MA', ?, ?, ?)", id, clinic, who, number, status, total, total, issued, due, admin);
        if (paid > 0) {
            jdbc.update("INSERT INTO payments (id, invoice_id, amount, method, payment_date, practice_id, recorded_by) VALUES (?, ?, ?, 'CASH', ?, ?, ?)",
                    UUID.randomUUID(), id, paid, issued, clinic, admin);
        }
        return id;
    }

    @Test
    void theTotalsCountInvoicesPastTheFirstTwoHundred() {
        LocalDate today = LocalDate.now();
        for (int i = 0; i < 230; i++) {
            invoice(practice, patient, "T1-" + tag(practice) + "-" + i, "PAID", 100, 100, today.minusDays(i), null);
        }
        UUID late = invoice(practice, patient, "T1-late-" + tag(practice), "PARTIALLY_PAID", 1000, 300, today.minusYears(1), today.minusMonths(11));
        invoice(practice, patient, "T1-open-" + tag(practice), "SENT", 500, 0, today, today.plusDays(10));
        invoice(practice, patient, "T1-draft-" + tag(practice), "DRAFT", 9999, 0, today, null);
        invoice(practice, patient, "T1-void-" + tag(practice), "CANCELLED", 8888, 0, today, today.minusDays(1));

        var totals = billing.getRegisterTotals();

        assertThat(totals.count()).isEqualTo(234);
        assertThat(totals.billed()).isEqualByComparingTo("24500");
        assertThat(totals.collected()).isEqualByComparingTo("23300");
        assertThat(totals.pending()).isEqualByComparingTo("500");
        assertThat(totals.overdue()).isEqualByComparingTo("700");
        assertThat(totals.byState()).containsEntry(InvoiceMoneyState.PAID, 230L).containsEntry(InvoiceMoneyState.PENDING, 1L)
                .containsEntry(InvoiceMoneyState.OVERDUE, 1L).containsEntry(InvoiceMoneyState.DRAFT, 1L).containsEntry(InvoiceMoneyState.CANCELLED, 1L);
        assertThat(totals.largestOverdue()).singleElement().satisfies(o -> {
            assertThat(o.id()).isEqualTo(late);
            assertThat(o.patientName()).isEqualTo("Yasmine Alaoui");
            assertThat(o.balanceDue()).isEqualByComparingTo("700");
        });
    }

    @Test
    void searchFindsAnOldInvoiceByNumberOrByEitherOrderOfTheName() {
        LocalDate today = LocalDate.now();
        UUID other = PostgresTestSupport.patient(jdbc, practice, "Omar", "Bennis", "1990-01-01", "0622222222", null);
        UUID old = invoice(practice, other, "T2_OLD%-" + tag(practice), "PAID", 100, 100, today.minusYears(3), null);
        for (int i = 0; i < 60; i++) {
            invoice(practice, patient, "T2-" + tag(practice) + "-" + i, "PAID", 100, 100, today, null);
        }

        assertThat(billing.searchInvoices("omar BEN", null, FIRST).getContent()).extracting(InvoiceResponse::getId).containsExactly(old);
        assertThat(billing.searchInvoices("bennis omar", null, FIRST).getContent()).extracting(InvoiceResponse::getId).containsExactly(old);
        assertThat(billing.searchInvoices("t2_old%", null, FIRST).getContent()).extracting(InvoiceResponse::getId).containsExactly(old);
        assertThat(billing.searchInvoices("omar", null, FIRST).getContent().get(0).getPatientName()).isEqualTo("Omar Bennis");
        assertThat(billing.searchInvoices("nobody", null, FIRST)).isEmpty();
    }

    @Test
    void aStateFilterPagesThroughEverythingOnce() {
        LocalDate today = LocalDate.now();
        for (int i = 0; i < 60; i++) {
            invoice(practice, patient, "T3-" + tag(practice) + "-" + i, "SENT", 100, 0, today, today.minusDays(1));
        }
        invoice(practice, patient, "T3-paid-" + tag(practice), "PAID", 100, 100, today, null);

        Set<UUID> seen = new HashSet<>();
        var first = billing.searchInvoices(null, InvoiceMoneyState.OVERDUE, FIRST);
        first.forEach(i -> seen.add(i.getId()));
        billing.searchInvoices(null, InvoiceMoneyState.OVERDUE, FIRST.next()).forEach(i -> seen.add(i.getId()));
        assertThat(first.getTotalElements()).isEqualTo(60);
        assertThat(seen).hasSize(60);

        seen.clear();
        billing.getInvoices(null, FIRST).forEach(i -> seen.add(i.getId()));
        billing.getInvoices(null, FIRST.next()).forEach(i -> seen.add(i.getId()));
        assertThat(seen).as("one day's invoices over two pages").hasSize(61);
    }

    @Test
    void anotherClinicsInvoicesAreNeverCountedOrFound() {
        LocalDate today = LocalDate.now();
        UUID elsewhere = PostgresTestSupport.newPractice(jdbc);
        UUID stranger = PostgresTestSupport.patient(jdbc, elsewhere, "Zineb", "Elsewhere", "1990-01-01", "0633333333", null);
        invoice(elsewhere, stranger, "T4-" + tag(elsewhere), "SENT", 700, 0, today, today.minusDays(3));

        assertThat(billing.getRegisterTotals().count()).isZero();
        assertThat(billing.searchInvoices("Zineb", null, FIRST)).isEmpty();
        assertThat(billing.searchInvoices(null, InvoiceMoneyState.OVERDUE, FIRST)).isEmpty();
    }
}
