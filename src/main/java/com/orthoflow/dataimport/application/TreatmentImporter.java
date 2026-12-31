package com.orthoflow.dataimport.application;

import com.orthoflow.common.security.CurrentUserProvider;
import com.orthoflow.dataimport.application.Draft.Record;
import com.orthoflow.dataimport.application.Draft.Status;
import com.orthoflow.dataimport.application.Draft.Written;
import com.orthoflow.treatment.application.dto.TreatmentRequest;
import com.orthoflow.treatment.application.service.TreatmentService;
import com.orthoflow.treatment.domain.model.Treatment;
import com.orthoflow.treatment.domain.repository.TreatmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** The price list. */
@Component
@RequiredArgsConstructor
class TreatmentImporter implements KindImporter {

    private static final Column NAME = Column.of("name", "Acte", "Treatment", "العلاج", 2, "acte", "actes", "soin", "soins", "prestation", "prestations", "=nom", "nom de l acte", "libelle", "designation",
            "intitule", "=traitement", "=traitements", "description de l acte", "service", "procedure", "الخدمه", "=name");
    private static final Column PRICE = Column.of("price", "Tarif (DH)", "Price (MAD)", "الثمن (درهم)", 3, "tarif", "tarifs", "prix", "montant", "honoraires", "price", "cout", "=pu", "fee", "الثمن", "السعر");
    private static final Column CODE = Column.of("code", "Code", "Code", "الرمز", 1, "code acte", "reference", "=ref", "=numero");
    private static final Column CATEGORY = Column.of("category", "Catégorie", "Category", "الصنف", 1, "categorie", "famille", "specialite", "rubrique", "=type", "groupe");
    private static final Column LENGTH = Column.of("duration", "Durée (minutes)", "Length (minutes)", "المدة (دقائق)", 1, "duree", "duration", "temps");
    private static final Column DESCRIPTION = Column.of("description", "Description", "Description", "الوصف", 1, "detail", "details", "remarque", "remarques", "observation", "observations", "notes");

    private final TreatmentService treatments;
    private final TreatmentRepository repository;
    private final CurrentUserProvider currentUser;
    private final JdbcTemplate jdbc;

    @Override
    public ImportKind kind() {
        return ImportKind.TREATMENTS;
    }

    @Override
    public List<Column> columns() {
        return List.of(NAME.needed(), PRICE.needed(), CATEGORY, LENGTH, CODE, DESCRIPTION);
    }

    @Override
    public List<String> example() {
        return List.of("Détartrage", "300", "Soins", "30", "", "");
    }

    /** As the price list itself: the dentist's to change. */
    @Override
    public boolean allowed() {
        return Set.of("DOCTOR", "ADMIN").contains(currentUser.requireRole());
    }

    private record Known(UUID id, String name, BigDecimal price, int line) {
    }

    @Override
    public void prepare(List<Draft> drafts, Context x) {
        Map<String, Known> byName = new HashMap<>(), byCode = new HashMap<>();
        jdbc.query("SELECT id, name, code, base_price FROM treatments WHERE practice_id = ?", rs -> {
            Known k = new Known(rs.getObject(1, UUID.class), rs.getString(2), rs.getBigDecimal(4), 0);
            byName.putIfAbsent(Column.norm(rs.getString(2)), k);
            byCode.putIfAbsent(rs.getString(3).toUpperCase(Locale.ROOT), k);
        }, x.practiceId());
        String section = null;
        for (Draft d : drafts) {
            if (heading(d)) {
                section = d.get("name").replaceFirst("[\\s:]+$", "");
                d.set(Status.HEADING);
                continue;
            }
            prepare(d, x, byName, byCode, section);
        }
    }

    /** "SOINS CONSERVATEURS" alone on its line names the acts under it. */
    private static boolean heading(Draft d) {
        String name = d.get("name");
        return !name.isBlank() && d.raw().entrySet().stream().allMatch(e -> e.getKey().equals("name") || e.getValue().isBlank())
                && name.matches(".*\\p{L}{3}.*") && (name.endsWith(":") || name.equals(name.toUpperCase(Locale.ROOT)));
    }

    private void prepare(Draft d, Context x, Map<String, Known> byName, Map<String, Known> byCode, String section) {
        String name = d.text("name", NAME, 255);
        if (name == null) d.problem("name", "nameMissing");
        d.show("name", name);
        BigDecimal price = null;
        if (!d.has("price")) d.problem("price", "missing", PRICE);
        else {
            price = Values.number(d.get("price"));
            if (price == null || price.signum() < 0) d.problem("price", "numberUnreadable", d.get("price"));
            else d.show("price", plain(price));
        }
        if (d.status() == Status.PROBLEM) return;

        String code = d.has("code") ? Values.cut(d.get("code").replaceAll("\\s+", "-").toUpperCase(Locale.ROOT), 50) : null;
        Known known = byName.get(Column.norm(name));
        if (known == null && code != null && byCode.containsKey(code) && Column.norm(byCode.get(code).name()).equals(Column.norm(name))) known = byCode.get(code);
        if (known != null) {
            if (known.line() > 0) d.exists("sameLine", known.line());
            else if (known.price().compareTo(price) == 0) d.exists("already");
            else if (x.options().updates()) change(d, known, price);
            else d.exists("priceDiffers", plain(known.price()), plain(price));
            return;
        }
        if (code != null && byCode.containsKey(code)) {
            d.warn("code", "codeChanged", code);
            code = null;
        }
        if (code == null) code = Codes.free(name, "ACTE", byCode.keySet());

        TreatmentRequest r = new TreatmentRequest();
        r.setName(name);
        r.setCode(code);
        r.setBasePrice(price);
        String category = d.has("category") ? d.text("category", CATEGORY, 50) : section == null ? null : Values.cut(sentence(section), 50);
        r.setCategory(category);
        r.setDescription(d.has("description") ? d.get("description") : null);
        if (d.has("duration")) {
            r.setDurationMinutes(Values.minutes(d.get("duration")));
            if (r.getDurationMinutes() == null) d.warn("duration", "numberDropped", LENGTH, d.get("duration"));
        }
        d.show("category", category);
        d.show("duration", r.getDurationMinutes());
        d.show("code", code);
        d.show("description", r.getDescription());
        Known added = new Known(null, name, price, d.number());
        byName.put(Column.norm(name), added);
        byCode.put(code, added);
        d.action(() -> List.of(new Written(Record.TREATMENT, treatments.saveTreatment(r, null).getId(), true, null)));
    }

    private void change(Draft d, Known known, BigDecimal price) {
        d.warn("price", "priceChanges", plain(known.price()), plain(price));
        d.set(Status.UPDATE);
        d.action(() -> {
            Treatment t = repository.findById(known.id()).orElseThrow();
            String before = t.getBasePrice().toPlainString();
            t.setBasePrice(price);
            repository.save(t);
            return List.of(new Written(Record.TREATMENT, known.id(), false, before));
        });
    }

    static String plain(BigDecimal n) {
        return n.stripTrailingZeros().toPlainString();
    }

    private static String sentence(String capitals) {
        return capitals.substring(0, 1).toUpperCase(Locale.ROOT) + capitals.substring(1).toLowerCase(Locale.ROOT);
    }
}
