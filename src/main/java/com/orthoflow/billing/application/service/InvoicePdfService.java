package com.orthoflow.billing.application.service;

import com.orthoflow.billing.domain.model.Invoice;
import com.orthoflow.billing.domain.model.InvoiceLine;
import com.orthoflow.billing.domain.model.Payment;
import com.orthoflow.billing.domain.model.PaymentPlan;
import com.orthoflow.billing.domain.model.PaymentPlanInstalment;
import com.orthoflow.billing.domain.repository.InvoiceRepository;
import com.orthoflow.common.exception.NotFoundException;
import com.orthoflow.export.application.dto.Letterhead;
import com.orthoflow.export.application.port.LetterheadProvider;
import com.orthoflow.export.infrastructure.Cells;
import com.orthoflow.export.infrastructure.PdfService;
import com.orthoflow.patient.application.port.PatientLookup;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The printed invoice, rendered here rather than in the browser (audit P1, P4). The browser drew it
 * with jsPDF from what it had loaded, which named the patient only when they were among the first 200
 * patients ("Patient: —" otherwise), had no letterhead, was not readable by a screen reader, and cost
 * the app jsPDF, html2canvas and canvg (about 750 kB) and DOMPurify's advisories.
 */
@Service
@RequiredArgsConstructor
public class InvoicePdfService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final InvoiceRepository invoices;
    private final PatientLookup patients;
    private final LetterheadProvider letterheads;
    private final PdfService pdf;
    private final com.orthoflow.billing.infrastructure.adapter.persistence.PaymentPlanJpaRepository plans;

    public record Rendered(String number, java.util.UUID patientId, byte[] bytes) {
    }

    @Transactional(readOnly = true)
    public Rendered render(java.util.UUID invoiceId, String requestedLang) {
        String lang = List.of("fr", "en", "ar").contains(requestedLang) ? requestedLang : "fr";
        Invoice invoice = invoices.findById(invoiceId).orElseThrow(() -> new NotFoundException("Invoice not found"));
        String name = patients.displayNames(invoice.getPracticeId(), List.of(invoice.getPatientId())).get(invoice.getPatientId());
        String code = patients.findIdentity(invoice.getPatientId()).map(i -> i.code()).orElse(null);

        BigDecimal paid = invoice.getPayments().stream().map(Payment::getAmount).filter(java.util.Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal total = nz(invoice.getTotal());
        List<Map<String, Object>> lines = new ArrayList<>();
        invoice.getLines().stream().sorted(Comparator.comparing(l -> l.getSortOrder() == null ? 0 : l.getSortOrder()))
                .forEach(line -> lines.add(line(line)));

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("number", invoice.getInvoiceNumber());
        view.put("patient", name == null || name.isBlank() ? "—" : name);
        view.put("patientCode", code);
        view.put("issued", day(invoice.getIssueDate()));
        view.put("due", invoice.getDueDate() == null ? null : day(invoice.getDueDate()));
        view.put("status", label(lang, "status." + invoice.getStatus().name()));
        view.put("currency", invoice.getCurrency() == null ? "MAD" : invoice.getCurrency());
        view.put("subtotal", money(invoice.getSubtotal()));
        view.put("discount", nz(invoice.getDiscountAmount()).signum() == 0 ? null : money(invoice.getDiscountAmount()));
        view.put("tax", money(invoice.getTaxAmount()));
        view.put("total", money(total));
        view.put("paid", money(paid));
        view.put("balance", money(total.subtract(paid).max(BigDecimal.ZERO)));
        view.put("lines", lines);
        PaymentPlan plan = plans.findByInvoiceIdOrderByCreatedAtDesc(invoice.getId()).stream()
                .filter(p -> p.getStatus() != PaymentPlan.Status.CANCELLED).findFirst().orElse(null);
        view.put("terms", terms(lang, invoice, plan));
        view.put("schedule", plan == null ? null : schedule(lang, plan, paid));
        view.put("notes", invoice.getNotes() == null || invoice.getNotes().isBlank() ? null : invoice.getNotes().strip());
        view.put("words", "fr".equals(lang) ? AmountInWords.french(total, "dirham", "centime") : null);

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("letterhead", letterheads.forPractice(invoice.getPracticeId()).requireFor(Letterhead.Use.FINANCIAL));
        model.put("labels", labels(lang));
        model.put("invoice", view);
        return new Rendered(invoice.getInvoiceNumber(), invoice.getPatientId(), pdf.render("invoice", model, lang));
    }

    /** "Paid on receipt", "One payment", "In 5 monthly instalments", or the deadline, as the header shows it. */
    private static String terms(String lang, Invoice invoice, PaymentPlan plan) {
        if (plan == null) return invoice.getDueDate() == null ? label(lang, "onReceipt") : label(lang, "single");
        if (plan.getInstalments().size() == 1) return label(lang, "single");
        return label(lang, "inParts").replace("{n}", String.valueOf(plan.getInstalments().size()))
                + " (" + label(lang, "freq." + plan.getFrequency().name()) + ")";
    }

    /** Each part, marked paid once the invoice's payments, counted in order, cover it. */
    private static List<Map<String, Object>> schedule(String lang, PaymentPlan plan, BigDecimal invoicePaid) {
        int n = plan.getInstalments().size();
        BigDecimal left = invoicePaid;
        List<Map<String, Object>> rows = new ArrayList<>();
        int k = 0;
        for (PaymentPlanInstalment part : plan.getInstalments()) {
            k++;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("part", part.getSeq() == 0 ? label(lang, "deposit") : k + " / " + n);
            m.put("due", day(part.getDueDate()));
            m.put("amount", money(part.getAmount()));
            String state = part.getStatus().name();
            if (part.getStatus() != PaymentPlanInstalment.Status.CANCELLED) {
                BigDecimal covered = left.min(part.getAmount()).max(part.getPaidAmount());
                left = left.subtract(covered).max(BigDecimal.ZERO);
                state = covered.compareTo(part.getAmount()) >= 0 ? "PAID" : "PENDING";
            }
            m.put("status", label(lang, "part." + state));
            rows.add(m);
        }
        return rows;
    }

    private static Map<String, Object> line(InvoiceLine line) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", line.getActCode() == null ? "" : line.getActCode());
        m.put("label", line.getLabel() == null ? "—" : line.getLabel());
        m.put("qty", line.getQuantity() == null ? "" : line.getQuantity().stripTrailingZeros().toPlainString());
        m.put("unit", money(line.getUnitPrice()));
        m.put("discount", line.getDiscountPct() == null || line.getDiscountPct().signum() == 0 ? ""
                : line.getDiscountPct().stripTrailingZeros().toPlainString() + " %");
        m.put("total", money(line.getLineTotal()));
        return m;
    }

    private static final Map<String, String[]> LABELS = Map.ofEntries(
            Map.entry("title", new String[] {"FACTURE", "INVOICE", "فاتورة"}),
            Map.entry("patient", new String[] {"Patient", "Patient", "المريض"}),
            Map.entry("file", new String[] {"Dossier", "File", "الملف"}),
            Map.entry("issued", new String[] {"Date", "Date", "التاريخ"}),
            Map.entry("due", new String[] {"Échéance", "Due", "تاريخ الاستحقاق"}),
            Map.entry("status", new String[] {"Statut", "Status", "الحالة"}),
            Map.entry("code", new String[] {"Code", "Code", "الرمز"}),
            Map.entry("description", new String[] {"Désignation", "Description", "البيان"}),
            Map.entry("qty", new String[] {"Qté", "Qty", "الكمية"}),
            Map.entry("unit", new String[] {"P.U.", "Unit price", "سعر الوحدة"}),
            Map.entry("discount", new String[] {"Remise", "Discount", "الخصم"}),
            Map.entry("total", new String[] {"Total", "Total", "المجموع"}),
            Map.entry("subtotal", new String[] {"Sous-total", "Subtotal", "المجموع الفرعي"}),
            Map.entry("tax", new String[] {"TVA", "Tax", "الضريبة"}),
            Map.entry("paid", new String[] {"Réglé", "Paid", "المدفوع"}),
            Map.entry("balance", new String[] {"Reste dû", "Balance due", "الباقي"}),
            Map.entry("billedTo", new String[] {"Facturé à", "Billed to", "فاتورة باسم"}),
            Map.entry("words", new String[] {"Arrêtée la présente facture à la somme de", "", ""}),
            Map.entry("payment", new String[] {"Règlement", "Payment", "الأداء"}),
            Map.entry("payBy", new String[] {"À régler avant le", "Payable by", "يؤدى قبل"}),
            Map.entry("questions", new String[] {"Une question ? Appelez le", "Questions? Call", "للاستفسار:"}),
            Map.entry("signature", new String[] {"Cachet et signature", "Stamp and signature", "الختم والتوقيع"}),
            Map.entry("terms", new String[] {"Règlement", "Payment", "طريقة الأداء"}),
            Map.entry("onReceipt", new String[] {"Payable à réception", "Payable on receipt", "يؤدى عند الاستلام"}),
            Map.entry("single", new String[] {"En une fois", "One payment", "دفعة واحدة"}),
            Map.entry("inParts", new String[] {"En {n} fois", "In {n} instalments", "على {n} دفعات"}),
            Map.entry("schedule", new String[] {"Échéancier de paiement", "Payment schedule", "جدول الأداء"}),
            Map.entry("part", new String[] {"Échéance", "Instalment", "الدفعة"}),
            Map.entry("dueOn", new String[] {"Date limite", "Due by", "آخر أجل"}),
            Map.entry("amount", new String[] {"Montant", "Amount", "المبلغ"}),
            Map.entry("deposit", new String[] {"Acompte", "Deposit", "تسبيق"}),
            Map.entry("perSchedule", new String[] {"Selon l'échéancier ci-dessus", "As per the schedule above", "حسب الجدول أعلاه"}),
            Map.entry("notes", new String[] {"Notes", "Notes", "ملاحظات"}),
            Map.entry("freq.WEEKLY", new String[] {"hebdomadaire", "weekly", "أسبوعي"}),
            Map.entry("freq.BIWEEKLY", new String[] {"toutes les deux semaines", "every two weeks", "كل أسبوعين"}),
            Map.entry("freq.MONTHLY", new String[] {"mensuel", "monthly", "شهري"}),
            Map.entry("freq.QUARTERLY", new String[] {"trimestriel", "quarterly", "فصلي"}),
            Map.entry("part.PENDING", new String[] {"À venir", "Due", "مستحقة"}),
            Map.entry("part.PAID", new String[] {"Réglée", "Paid", "مدفوعة"}),
            Map.entry("part.CANCELLED", new String[] {"Annulée", "Cancelled", "ملغاة"}),
            Map.entry("status.DRAFT", new String[] {"Brouillon", "Draft", "مسودة"}),
            Map.entry("status.SENT", new String[] {"Émise", "Issued", "صادرة"}),
            Map.entry("status.PARTIALLY_PAID", new String[] {"Partiellement réglée", "Partly paid", "مدفوعة جزئياً"}),
            Map.entry("status.PAID", new String[] {"Réglée", "Paid", "مدفوعة"}),
            Map.entry("status.CANCELLED", new String[] {"Annulée", "Cancelled", "ملغاة"}));

    private static String label(String lang, String key) {
        String[] texts = LABELS.get(key);
        return texts == null ? key : texts["en".equals(lang) ? 1 : "ar".equals(lang) ? 2 : 0];
    }

    private static Map<String, String> labels(String lang) {
        Map<String, String> out = new LinkedHashMap<>();
        LABELS.keySet().stream().filter(k -> !k.startsWith("status.") && !k.startsWith("freq.") && !k.startsWith("part.")).forEach(k -> out.put(k, label(lang, k)));
        return out;
    }

    private static String day(LocalDate date) {
        return date == null ? "—" : DAY.format(date);
    }

    private static String money(BigDecimal value) {
        return Cells.money(nz(value));
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
