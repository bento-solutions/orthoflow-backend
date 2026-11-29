package com.orthoflow.billing.application.service;

import com.orthoflow.clinical.application.service.ClinicalRecordService;
import com.orthoflow.common.exception.NotFoundException;
import com.orthoflow.export.application.dto.Letterhead;
import com.orthoflow.export.application.port.LetterheadProvider;
import com.orthoflow.export.infrastructure.Cells;
import com.orthoflow.export.infrastructure.PdfService;
import com.orthoflow.patient.application.port.PatientIdentity;
import com.orthoflow.patient.application.port.PatientLookup;
import com.orthoflow.treatment.domain.model.PatientTreatment;
import com.orthoflow.treatment.domain.model.PatientTreatmentStatus;
import com.orthoflow.treatment.domain.repository.PatientTreatmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Generates a patient's dental quote (Devis) PDF from their planned and active
 * treatments on file, rendered in the clinic's shared letterhead frame.
 */
@Service
@RequiredArgsConstructor
public class DevisPdfService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter REF_DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final PatientLookup patients;
    private final PatientTreatmentRepository treatments;
    private final ClinicalRecordService clinical;
    private final LetterheadProvider letterheads;
    private final PdfService pdf;

    public record Rendered(String number, byte[] bytes) {
    }

    @Transactional(readOnly = true)
    public Rendered render(UUID practiceId, UUID patientId, String requestedLang) {
        String lang = List.of("fr", "en", "ar").contains(requestedLang) ? requestedLang : "fr";
        PatientIdentity patient = patients.findIdentity(patientId)
                .orElseThrow(() -> new NotFoundException("Patient not found: " + patientId));
        Letterhead letterhead = letterheads.forPractice(practiceId).requireFor(Letterhead.Use.FINANCIAL);

        List<PatientTreatment> items = treatments.findByPatientId(patientId).stream()
                .filter(t -> t.getStatus() == PatientTreatmentStatus.PLANNED || t.getStatus() == PatientTreatmentStatus.ACTIVE)
                .toList();

        List<Map<String, Object>> lines = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (PatientTreatment pt : items) {
            BigDecimal price = pt.getTreatment().getBasePrice() == null ? BigDecimal.ZERO : pt.getTreatment().getBasePrice();
            total = total.add(price);
            lines.add(Map.of(
                    "code", pt.getTreatment().getActCode() == null ? pt.getTreatment().getCode() : pt.getTreatment().getActCode(),
                    "label", pt.getTreatment().getName(),
                    "teeth", pt.getTeeth() == null ? "—" : pt.getTeeth(),
                    "total", Cells.money(price) + " MAD"));
        }
        if (lines.isEmpty()) {
            // Fall back to required tooth findings on the chart so an initial exam still prints a meaningful quote.
            clinical.listFindingHistory(patientId).stream()
                    .filter(f -> "ACTIVE".equals(f.status()) && "TREATMENT_REQUIRED".equals(f.kind()))
                    .forEach(f -> lines.add(Map.of(
                            "code", f.findingCode(),
                            "label", f.note() != null && !f.note().isBlank() ? f.note() : f.findingCode(),
                            "teeth", f.fdi() == null ? "—" : f.fdi(),
                            "total", "—")));
        }

        LocalDate today = LocalDate.now();
        String code = patient.code() == null ? patientId.toString().substring(0, 6).toUpperCase() : patient.code();
        String number = "DEV-" + code + "-" + REF_DAY.format(today);

        Map<String, Object> devis = new LinkedHashMap<>();
        devis.put("number", number);
        devis.put("patient", patient.fullName());
        devis.put("patientCode", patient.code());
        devis.put("issued", DAY.format(today));
        devis.put("validUntil", DAY.format(today.plusDays(30)));
        devis.put("currency", "MAD");
        devis.put("total", Cells.money(total));
        devis.put("lines", lines);
        devis.put("words", "fr".equals(lang) && total.signum() > 0 ? AmountInWords.french(total, "dirham", "centime") : null);

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("letterhead", letterhead);
        model.put("labels", labels(lang));
        model.put("devis", devis);
        return new Rendered(number, pdf.render("devis", model, lang));
    }

    private static final Map<String, String[]> LABELS = Map.ofEntries(
            Map.entry("title", new String[]{"DEVIS", "QUOTE", "بيان تقديري"}),
            Map.entry("patient", new String[]{"Patient", "Patient", "المريض"}),
            Map.entry("file", new String[]{"Dossier", "File", "الملف"}),
            Map.entry("issued", new String[]{"Date", "Date", "التاريخ"}),
            Map.entry("validUntil", new String[]{"Valable jusqu'au", "Valid until", "صالح إلى"}),
            Map.entry("code", new String[]{"Code", "Code", "الرمز"}),
            Map.entry("description", new String[]{"Désignation", "Description", "البيان"}),
            Map.entry("teeth", new String[]{"Dents", "Teeth", "الأسنان"}),
            Map.entry("amount", new String[]{"Montant", "Amount", "المبلغ"}),
            Map.entry("total", new String[]{"Total estimé", "Estimated total", "المجموع التقديري"}),
            Map.entry("words", new String[]{"Arrêté le présent devis à la somme de", "", ""}),
            Map.entry("patientSignature", new String[]{"Bon pour accord (Patient)", "Approved by patient", "موافقة المريض"}),
            Map.entry("signature", new String[]{"Cachet et signature", "Stamp and signature", "الختم والتوقيع"}));

    private static Map<String, String> labels(String lang) {
        int idx = "en".equals(lang) ? 1 : "ar".equals(lang) ? 2 : 0;
        Map<String, String> out = new LinkedHashMap<>();
        LABELS.forEach((k, v) -> out.put(k, v[idx]));
        return out;
    }
}
