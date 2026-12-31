package com.orthoflow.dataimport.application;

import com.orthoflow.auth.domain.model.Permission;
import com.orthoflow.common.security.CurrentUserProvider;
import com.orthoflow.dataimport.application.Draft.Record;
import com.orthoflow.dataimport.application.Draft.Written;
import com.orthoflow.inventory.application.dto.SupplierRequest;
import com.orthoflow.inventory.application.service.StockService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Suppliers and dental laboratories. */
@Component
@RequiredArgsConstructor
class SupplierImporter implements KindImporter {

    private static final Column NAME = Column.of("name", "Fournisseur", "Supplier", "المورد", 3, "fournisseur", "raison sociale", "societe", "entreprise", "supplier", "laboratoire", "labo", "company",
            "nom du fournisseur", "=vendor", "الشركه");
    private static final Column CONTACT = Column.of("contactName", "Personne à contacter", "Contact person", "الشخص المسؤول", 2, "contact", "interlocuteur", "commercial", "representant", "delegue", "contact name");
    private static final Column PHONE = Column.of("phone", "Téléphone", "Phone", "الهاتف", 1, "tel", "telephone", "gsm", "portable", "mobile", "phone number", "هاتف");
    private static final Column EMAIL = Column.of("email", "E-mail", "Email", "البريد الإلكتروني", 1, "mail", "email", "e mail", "courriel", "adresse mail", "adresse email", "البريد");
    private static final Column ADDRESS = Column.of("address", "Adresse", "Address", "العنوان", 1, "adresse", "address", "ville");
    private static final Column TYPE = Column.of("type", "Type (fournisseur ou labo)", "Type (supplier or lab)", "النوع (مورد أو مختبر)", 1, "=type", "=categorie", "activite");

    private final StockService stock;
    private final CurrentUserProvider currentUser;
    private final JdbcTemplate jdbc;

    @Override
    public ImportKind kind() {
        return ImportKind.SUPPLIERS;
    }

    /** "Nom" alone is a supplier's name only once the file is known to be a list of suppliers. */
    @Override
    public List<Column> columns() {
        return List.of(new Column(NAME.key(), NAME.fr(), NAME.en(), NAME.ar(), true, NAME.weight(),
                        java.util.stream.Stream.concat(NAME.aliases().stream(), java.util.stream.Stream.of("=nom", "=name", "=الاسم")).toList()),
                TYPE, CONTACT, PHONE, EMAIL, ADDRESS);
    }

    @Override
    public List<String> example() {
        return List.of("Dentaire Plus", "Fournisseur", "Karim", "0522334455", "contact@exemple.ma", "Casablanca");
    }

    @Override
    public boolean allowed() {
        return currentUser.hasAuthority(Permission.STOCK_WRITE.name());
    }

    @Override
    public void prepare(List<Draft> drafts, Context x) {
        Map<String, Integer> names = new HashMap<>();
        jdbc.query("SELECT name FROM suppliers WHERE practice_id = ?", rs -> {
            names.put(Column.norm(rs.getString(1)), 0);
        }, x.practiceId());
        for (Draft d : drafts) {
            String name = d.text("name", NAME, 255);
            if (name == null) {
                d.problem("name", "nameMissing");
                continue;
            }
            d.show("name", name);
            Integer line = names.get(Column.norm(name));
            if (line != null) {
                if (line > 0) d.exists("sameLine", line);
                else d.exists("already");
                continue;
            }
            names.put(Column.norm(name), d.number());
            SupplierRequest r = new SupplierRequest();
            r.setName(name);
            r.setContactName(d.text("contactName", CONTACT, 255));
            if (d.has("phone")) {
                List<String> phones = Values.phones(d.get("phone"));
                if (phones.isEmpty()) d.warn("phone", "phoneDropped", d.get("phone"));
                else r.setPhone(Values.cut(String.join(" / ", phones), 50));
            }
            if (d.has("email")) {
                r.setEmail(Values.email(d.get("email")));
                if (r.getEmail() == null) d.warn("email", "emailDropped", d.get("email"));
            }
            r.setAddress(d.has("address") ? d.get("address") : null);
            boolean lab = Column.norm(d.get("type") + " " + name).matches(".*(labo|prothes|\\blab\\b|مختبر).*");
            r.setKind(lab ? "LAB" : "SUPPLIER");
            d.show("type", r.getKind());
            d.show("contactName", r.getContactName());
            d.show("phone", r.getPhone());
            d.show("email", r.getEmail());
            d.show("address", r.getAddress());
            d.action(() -> List.of(new Written(Record.SUPPLIER, stock.saveSupplier(r, null).getId(), true, null)));
        }
    }
}
