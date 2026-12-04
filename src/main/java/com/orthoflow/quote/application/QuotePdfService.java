package com.orthoflow.quote.application;

import com.orthoflow.billing.application.service.AmountInWords;
import com.orthoflow.common.exception.NotFoundException;
import com.orthoflow.common.security.CurrentUserProvider;
import com.orthoflow.export.application.dto.Letterhead;
import com.orthoflow.export.application.port.LetterheadProvider;
import com.orthoflow.export.infrastructure.Cells;
import com.orthoflow.export.infrastructure.PdfService;
import com.orthoflow.patient.application.port.PatientLookup;
import com.orthoflow.quote.domain.model.Quote;
import com.orthoflow.quote.domain.model.QuoteLine;
import com.orthoflow.quote.infrastructure.QuoteJpaRepository;
import com.orthoflow.team.application.service.PractitionerService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** The printed devis, in the clinic's letterhead, in fr, en or ar, like the invoice. */
@Service
@RequiredArgsConstructor
public class QuotePdfService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final QuoteJpaRepository quotes;
    private final PatientLookup patients;
    private final PractitionerService practitioners;
    private final LetterheadProvider letterheads;
    private final PdfService pdf;
    private final CurrentUserProvider currentUser;

    public record Rendered(String number, byte[] bytes, UUID practiceId, UUID patientId) {
        public Rendered(String number, byte[] bytes) {
            this(number, bytes, null, null);
        }
    }

    @Transactional(readOnly = true)
    public Rendered render(UUID quoteId, String requestedLang) {
        String lang = List.of("fr", "en", "ar").contains(requestedLang) ? requestedLang : "fr";
        Quote quote = quotes.findById(quoteId).filter(q -> QuoteAccess.mayRead(q, currentUser.require()))
                .orElseThrow(() -> new NotFoundException("Devis introuvable"));
        String name = patients.displayNames(quote.getPracticeId(), List.of(quote.getPatientId())).get(quote.getPatientId());
        String code = patients.findIdentity(quote.getPatientId()).map(i -> i.code()).orElse(null);
        String practitioner = quote.getPractitionerId() == null ? null
                : Optional.ofNullable(practitioners.byIds(Set.of(quote.getPractitionerId())).get(quote.getPractitionerId()))
                        .map(p -> p.getDisplayName()).orElse(null);

        List<Map<String, Object>> lines = new ArrayList<>();
        quote.getLines().stream()
                .filter(l -> quote.getStatus() != com.orthoflow.quote.domain.model.QuoteStatus.ACCEPTED || Boolean.TRUE.equals(l.getAccepted()))
                .sorted(Comparator.comparing(l -> l.getSortOrder() == null ? 0 : l.getSortOrder()))
                .forEach(l -> lines.add(line(l)));
        BigDecimal total = nz(quote.getTotal());

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("number", quote.getQuoteNumber());
        view.put("patient", name == null || name.isBlank() ? "—" : name);
        view.put("patientCode", code);
        view.put("practitioner", practitioner);
        view.put("title", quote.getTitle());
        view.put("issued", day(quote.getIssueDate()));
        view.put("validUntil", day(quote.getValidUntil()));
        view.put("currency", quote.getCurrency() == null ? "MAD" : quote.getCurrency());
        view.put("subtotal", money(quote.getSubtotal()));
        view.put("discount", nz(quote.getDiscountAmount()).signum() == 0 ? null : money(quote.getDiscountAmount()));
        view.put("total", money(total));
        view.put("lines", lines);
        view.put("notes", quote.getNotes());
        view.put("words", "fr".equals(lang) ? AmountInWords.french(total, "dirham", "centime") : null);

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("letterhead", letterheads.forPractice(quote.getPracticeId()).requireFor(Letterhead.Use.FINANCIAL));
        model.put("labels", labels(lang, day(quote.getValidUntil())));
        model.put("quote", view);
        return new Rendered(quote.getQuoteNumber(), pdf.render("quote", model, lang),
                quote.getPracticeId(), quote.getPatientId());
    }

    private static Map<String, Object> line(QuoteLine line) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", line.getActCode() == null ? "" : line.getActCode());
        m.put("label", line.getLabel() == null ? "—" : line.getLabel());
        m.put("teeth", line.getTeeth() == null ? "" : line.getTeeth().replace(",", ", "));
        m.put("qty", line.getQuantity() == null ? "" : line.getQuantity().stripTrailingZeros().toPlainString());
        m.put("unit", money(line.getUnitPrice()));
        m.put("discount", line.getDiscountPct() == null || line.getDiscountPct().signum() == 0 ? ""
                : line.getDiscountPct().stripTrailingZeros().toPlainString() + " %");
        m.put("total", money(line.getLineTotal()));
        return m;
    }

    private static final Map<String, String[]> LABELS = Map.ofEntries(
            Map.entry("title", new String[] {"DEVIS", "ESTIMATE", "عرض أسعار"}),
            Map.entry("patient", new String[] {"Patient", "Patient", "المريض"}),
            Map.entry("file", new String[] {"Dossier", "File", "الملف"}),
            Map.entry("issued", new String[] {"Date", "Date", "التاريخ"}),
            Map.entry("validUntil", new String[] {"Valable jusqu'au", "Valid until", "صالح إلى غاية"}),
            Map.entry("practitioner", new String[] {"Praticien", "Practitioner", "الطبيب"}),
            Map.entry("code", new String[] {"Code", "Code", "الرمز"}),
            Map.entry("description", new String[] {"Désignation", "Description", "البيان"}),
            Map.entry("teeth", new String[] {"Dents", "Teeth", "الأسنان"}),
            Map.entry("qty", new String[] {"Qté", "Qty", "الكمية"}),
            Map.entry("unit", new String[] {"P.U.", "Unit price", "سعر الوحدة"}),
            Map.entry("discount", new String[] {"Remise", "Discount", "الخصم"}),
            Map.entry("total", new String[] {"Total", "Total", "المجموع"}),
            Map.entry("subtotal", new String[] {"Sous-total", "Subtotal", "المجموع الفرعي"}),
            Map.entry("words", new String[] {"Arrêté le présent devis à la somme de", "", ""}),
            Map.entry("validity", new String[] {
                    "Devis valable jusqu'au %s. Les honoraires peuvent être ajustés si le plan de traitement évolue.",
                    "This estimate is valid until %s. Fees may be adjusted if the treatment plan changes.",
                    "هذا العرض صالح إلى غاية %s. قد تتغير الأتعاب إذا تغيرت خطة العلاج."}),
            Map.entry("consent", new String[] {"Bon pour accord", "Agreed", "موافقة"}),
            Map.entry("consentHint", new String[] {"Date et signature du patient", "Patient's date and signature", "تاريخ وتوقيع المريض"}),
            Map.entry("signature", new String[] {"Cachet et signature", "Stamp and signature", "الختم والتوقيع"}));

    private static Map<String, String> labels(String lang, String validUntil) {
        int at = "en".equals(lang) ? 1 : "ar".equals(lang) ? 2 : 0;
        Map<String, String> out = new LinkedHashMap<>();
        LABELS.forEach((k, v) -> out.put(k, "validity".equals(k) ? String.format(v[at], validUntil) : v[at]));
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
