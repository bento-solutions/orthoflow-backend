package com.orthoflow.dataimport.application;

import com.orthoflow.auth.domain.model.Permission;
import com.orthoflow.common.security.CurrentUserProvider;
import com.orthoflow.dataimport.application.Draft.Record;
import com.orthoflow.dataimport.application.Draft.Status;
import com.orthoflow.dataimport.application.Draft.Written;
import com.orthoflow.inventory.application.dto.StockItemRequest;
import com.orthoflow.inventory.application.dto.SupplierRequest;
import com.orthoflow.inventory.application.service.StockService;
import com.orthoflow.inventory.domain.model.StockCategory;
import com.orthoflow.inventory.domain.model.UnitOfMeasure;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** The stock room: what there is, how much, and from whom. */
@Component
@RequiredArgsConstructor
class StockImporter implements KindImporter {

    private static final Column NAME = Column.of("name", "Article", "Item", "المنتج", 2, "article", "articles", "produit", "produits", "designation", "=nom", "libelle", "nom du produit", "nom de l article",
            "materiel", "consommable", "item", "product", "=description", "الماده", "=name");
    private static final Column QUANTITY = Column.of("quantity", "Quantité en stock", "Quantity in stock", "الكمية المتوفرة", 3, "quantite", "qte", "=qt", "=stock", "stock actuel", "en stock", "quantity",
            "qty", "الكميه");
    private static final Column UNIT = Column.of("unit", "Unité", "Unit", "الوحدة", 2, "unite", "conditionnement", "unit", "=u");
    private static final Column PRICE = Column.of("purchasePrice", "Prix d'achat (DH)", "Purchase price (MAD)", "ثمن الشراء (درهم)", 2, "prix d achat", "prix achat", "prix unitaire", "=prix", "=pu", "=cout",
            "purchase price", "unit price", "=price", "ثمن الشراء");
    private static final Column MINIMUM = Column.of("minimum", "Stock minimum", "Minimum stock", "الحد الأدنى", 3, "stock min", "seuil", "seuil d alerte", "minimum", "quantite minimum", "stock d alerte", "reorder level");
    private static final Column CATEGORY = Column.of("category", "Catégorie", "Category", "الصنف", 1, "categorie", "famille", "=type", "rubrique");
    private static final Column SKU = Column.of("sku", "Référence", "Reference", "المرجع", 2, "reference", "=ref", "=code", "code article", "code produit", "sku", "code barre", "barcode");
    private static final Column SUPPLIER = Column.of("supplier", "Fournisseur", "Supplier", "المورد", 1, "fournisseur", "supplier", "vendeur", "marque et fournisseur");
    private static final Column NOTES = Column.of("notes", "Remarques", "Notes", "ملاحظات", 1, "note", "remarque", "observation", "observations", "commentaire");

    private final StockService stock;
    private final CurrentUserProvider currentUser;
    private final JdbcTemplate jdbc;

    @Override
    public ImportKind kind() {
        return ImportKind.STOCK;
    }

    @Override
    public List<Column> columns() {
        return List.of(NAME.needed(), QUANTITY, UNIT, PRICE, MINIMUM, CATEGORY, SUPPLIER, SKU, NOTES);
    }

    @Override
    public List<String> example() {
        return List.of("Gants nitrile M", "12", "Boîte", "65", "3", "Hygiène", "", "", "");
    }

    @Override
    public boolean allowed() {
        return currentUser.hasAuthority(Permission.STOCK_WRITE.name());
    }

    /** A supplier known, or to be made with the first item that names it. */
    private static final class Source {
        UUID id;
        String name;
    }

    @Override
    public void prepare(List<Draft> drafts, Context x) {
        Map<String, Integer> names = new HashMap<>(), skus = new HashMap<>();
        jdbc.query("SELECT name, sku FROM stock_items WHERE practice_id = ?", rs -> {
            names.put(Column.norm(rs.getString(1)), 0);
            skus.put(rs.getString(2).toUpperCase(Locale.ROOT), 0);
        }, x.practiceId());
        Map<String, Source> suppliers = new HashMap<>();
        jdbc.query("SELECT id, name FROM suppliers WHERE practice_id = ?", rs -> {
            Source s = new Source();
            s.id = rs.getObject(1, UUID.class);
            s.name = rs.getString(2);
            suppliers.putIfAbsent(Column.norm(s.name), s);
        }, x.practiceId());
        for (Draft d : drafts) prepare(d, x, names, skus, suppliers);
    }

    private void prepare(Draft d, Context x, Map<String, Integer> names, Map<String, Integer> skus, Map<String, Source> suppliers) {
        String name = d.text("name", NAME, 255);
        if (name == null) d.problem("name", "nameMissing");
        d.show("name", name);
        BigDecimal quantity = BigDecimal.ZERO;
        if (d.has("quantity")) {
            // "12 boîtes" in one cell.
            quantity = Values.number(d.get("quantity").replaceFirst("(?<=\\d)\\s*\\p{L}[\\p{L}\\s.()]*$", ""));
            if (quantity == null || quantity.signum() < 0) d.problem("quantity", "numberUnreadable", d.get("quantity"));
            else d.show("quantity", TreatmentImporter.plain(quantity));
        }
        if (d.status() == Status.PROBLEM) return;

        String sku = d.has("sku") ? Values.cut(d.get("sku").replaceAll("\\s+", "-").toUpperCase(Locale.ROOT), 100) : null;
        Integer line = names.get(Column.norm(name));
        if (line == null && sku != null) line = skus.get(sku);
        if (line != null) {
            if (line > 0) d.exists("sameLine", line);
            else d.exists("already");
            return;
        }
        if (sku == null) sku = Codes.free(name, "ART", skus.keySet());

        StockItemRequest r = new StockItemRequest();
        r.setName(name);
        r.setSku(sku);
        r.setCategory(category(d.get("category") + " " + name));
        UnitOfMeasure measure = measure(d.has("unit") ? d.get("unit") : d.get("quantity"));
        String unit = d.has("unit") ? Values.cut(d.get("unit"), 20) : label(measure);
        r.setUnit(unit);
        r.setUnitLabel(unit);
        r.setUnitOfMeasure(measure);
        r.setUnitSize(BigDecimal.ONE);
        BigDecimal price = d.has("purchasePrice") ? Values.number(d.get("purchasePrice")) : null;
        if (price == null || price.signum() < 0) {
            if (d.has("purchasePrice")) d.warn("purchasePrice", "numberDropped", PRICE, d.get("purchasePrice"));
            else d.warn("purchasePrice", "noPurchasePrice");
            price = BigDecimal.ZERO;
        }
        r.setPurchasePrice(price);
        BigDecimal minimum = d.has("minimum") ? Values.number(d.get("minimum")) : BigDecimal.ZERO;
        if (minimum == null || minimum.signum() < 0) {
            d.warn("minimum", "numberDropped", MINIMUM, d.get("minimum"));
            minimum = BigDecimal.ZERO;
        }
        r.setMinimumStock(minimum);
        r.setInitialStock(quantity);
        r.setDecimalSupported(quantity.stripTrailingZeros().scale() > 0);
        r.setNotes(d.has("notes") ? d.get("notes") : null);
        d.show("unit", unit);
        d.show("purchasePrice", TreatmentImporter.plain(price));
        d.show("minimum", TreatmentImporter.plain(minimum));
        d.show("category", r.getCategory());
        d.show("sku", sku);
        d.show("notes", r.getNotes());

        Source supplier = null;
        if (d.has("supplier")) {
            String from = d.text("supplier", SUPPLIER, 255);
            supplier = suppliers.get(Column.norm(from));
            if (supplier == null) {
                supplier = new Source();
                supplier.name = from;
                suppliers.put(Column.norm(from), supplier);
                d.warn("supplier", "newSupplier", from);
            }
            d.show("supplier", supplier.name);
        }
        names.put(Column.norm(name), d.number());
        skus.put(sku, d.number());

        final Source from = supplier;
        d.action(() -> {
            List<Written> written = new ArrayList<>();
            if (from != null) {
                if (from.id == null) {
                    SupplierRequest s = new SupplierRequest();
                    s.setName(from.name);
                    d.onFailure(() -> from.id = null);
                    from.id = stock.saveSupplier(s, null).getId();
                    written.add(new Written(Record.SUPPLIER, from.id, true, null));
                }
                r.setSupplierId(from.id);
            }
            written.add(new Written(Record.STOCK_ITEM, stock.createStockItem(r, x.userId()).getId(), true, null));
            return written;
        });
    }

    private static StockCategory category(String raw) {
        String n = Column.norm(raw);
        if (n.matches(".*(anesth|carpule|articaine|lidocaine|تخدير).*")) return StockCategory.ANESTHESIA;
        if (n.matches(".*(orthodon|bracket|elastique|elastomer|ligature|gouttiere|تقويم).*")) return StockCategory.ORTHODONTIC_PARTS;
        if (n.matches(".*(hygiene|gant|masque|desinfect|steril|charlotte|savon|gel hydro|نظافه|قفاز).*")) return StockCategory.HYGIENE;
        if (n.matches(".*(instrument|davier|curette|miroir|sonde|turbine|contre angle|pince|ادوات).*")) return StockCategory.INSTRUMENTS;
        if (n.matches(".*(medicament|antibio|antalgique|ibuprof|paracetamol|amoxi|دواء|ادويه).*")) return StockCategory.MEDICATION;
        return StockCategory.CONSUMABLES;
    }

    private static UnitOfMeasure measure(String raw) {
        String n = Column.norm(raw).replaceAll("^\\d+ ?", "");
        if (n.matches("(boite|bte|box|علبه).*")) return UnitOfMeasure.BOX;
        if (n.matches("(paire|pair|زوج).*")) return UnitOfMeasure.PAIR;
        if (n.matches("(paquet|pack|sachet|lot|carton|حزمه).*")) return UnitOfMeasure.PACK;
        if (n.matches("(carpule|cartouche|cartridge).*")) return UnitOfMeasure.CARTRIDGE;
        return switch (n) {
            case "mg" -> UnitOfMeasure.MILLIGRAM;
            case "g", "gr", "gramme", "grammes" -> UnitOfMeasure.GRAM;
            case "ml", "millilitre", "millilitres" -> UnitOfMeasure.MILLILITRE;
            case "l", "litre", "litres" -> UnitOfMeasure.LITRE;
            case "mm" -> UnitOfMeasure.MILLIMETRE;
            case "cm" -> UnitOfMeasure.CENTIMETRE;
            case "metre", "metres" -> UnitOfMeasure.METRE;
            default -> UnitOfMeasure.PIECE;
        };
    }

    private static String label(UnitOfMeasure m) {
        return switch (m) {
            case BOX -> "Boîte";
            case PAIR -> "Paire";
            case PACK -> "Paquet";
            case CARTRIDGE -> "Cartouche";
            default -> "Pièce";
        };
    }
}
