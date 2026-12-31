package com.orthoflow.dataimport.application;

import com.orthoflow.dataimport.application.files.Sheet;
import com.orthoflow.dataimport.application.files.Sheet.Line;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Works out what a sheet holds: which line has the titles, what list it is (patients, appointments…) and
 * which column is which field. Nobody should have to say, though everything here can be corrected on screen.
 */
public final class Recognizer {

    private static final int LOOK = 25;

    /** @param key the field it fills, null for a column that is not used */
    public record Found(int index, String title, String key, boolean guessed) {
    }

    /**
     * @param sure   the titles say what the file is; otherwise the person is asked to confirm
     * @param titled a line of titles was found
     */
    public record Recognition(ImportKind kind, boolean sure, boolean titled, List<Found> columns, List<Line> data, double score) {

        public Integer indexOf(String key) {
            return columns.stream().filter(c -> key.equals(c.key())).map(Found::index).findFirst().orElse(null);
        }
    }

    private final Map<ImportKind, List<Column>> fields;

    public Recognizer(Map<ImportKind, List<Column>> fields) {
        this.fields = new EnumMap<>(fields);
    }

    /**
     * @param hint    the file's and the sheet's names
     * @param forced  the kind the person chose, or null
     * @param mapping the columns as the person set them (index to key, "" for none), or null
     */
    public Recognition recognize(Sheet sheet, String hint, ImportKind forced, Map<Integer, String> mapping) {
        List<Line> lines = sheet.lines();
        int header = -1;
        ImportKind kind = null;
        Map<Integer, String> keys = Map.of();
        double best = 0, second = 0;
        for (int i = 0; i < Math.min(LOOK, lines.size()); i++) {
            List<String> cells = lines.get(i).cells();
            if (!couldBeTitles(cells)) continue;
            for (ImportKind k : ImportKind.values()) {
                if (forced != null && k != forced || !fields.containsKey(k)) continue;
                Map<Integer, String> found = assign(k, cells);
                double score = score(k, cells, found, hint);
                if (score > best) {
                    if (kind != k) second = best;
                    best = score;
                    header = i;
                    kind = k;
                    keys = found;
                } else if (k != kind && score > second) {
                    second = score;
                }
            }
        }
        boolean titled = header >= 0;
        List<Line> data = new ArrayList<>(lines.subList(titled ? header + 1 : 0, lines.size()));
        int width = lines.stream().limit(500).mapToInt(l -> l.cells().size()).max().orElse(0);
        List<String> titles = titled ? lines.get(header).cells() : List.of();
        if (titled) {
            // A list printed page after page repeats its titles, and what stands above them.
            Set<String> above = new HashSet<>();
            for (Line l : lines.subList(0, header + 1)) above.add(whole(l));
            data.removeIf(l -> above.contains(whole(l)));
        }
        data.removeIf(Recognizer::footer);

        Map<Integer, String> guessed = new HashMap<>();
        if (!titled) {
            Map<Integer, Type> types = new HashMap<>();
            for (int c = 0; c < width; c++) types.put(c, type(data, c));
            kind = forced != null ? forced : fromContent(types, hint);
            guessed = fromTypes(kind, types);
        } else if (kind == ImportKind.PATIENTS) {
            Set<String> taken = new HashSet<>(keys.values());
            for (int c = 0; c < width; c++) {
                if (keys.containsKey(c) || Column.norm(c < titles.size() ? titles.get(c) : "").contains("fax")) continue;
                String key = switch (type(data, c)) {
                    case EMAIL -> "email";
                    case PHONE -> "phone";
                    case CIN -> "cin";
                    default -> null;
                };
                if (key != null && taken.add(key)) guessed.put(c, key);
            }
        }

        List<Found> columns = new ArrayList<>();
        for (int c = 0; c < width; c++) {
            final int at = c;
            String title = c < titles.size() ? titles.get(c) : "";
            boolean used = data.stream().limit(2000).anyMatch(l -> !l.cell(at).isBlank());
            if (title.isBlank() && !used) continue;
            if (mapping != null) {
                String key = mapping.get(c);
                ImportKind chosen = kind;
                boolean known = key != null && fields.get(chosen).stream().anyMatch(f -> f.key().equals(key));
                columns.add(new Found(c, title, known ? key : null, false));
            } else {
                columns.add(new Found(c, title, keys.getOrDefault(c, guessed.get(c)), guessed.containsKey(c)));
            }
        }
        boolean sure = forced != null || (titled && best >= 4 && best - second >= 1);
        return new Recognition(kind, sure, titled, columns, data, titled ? best : Math.min(0.5, data.size() / 1000.0));
    }

    private static String whole(Line line) {
        return Column.norm(String.join(" ", line.cells()));
    }

    private static boolean couldBeTitles(List<String> cells) {
        int filled = 0;
        for (String c : cells) {
            if (c.isBlank()) continue;
            filled++;
            if (c.length() > 80 || c.contains("@") || c.matches(".*\\d{4,}.*") || Values.date(c, false, true) != null) return false;
        }
        return filled > 0;
    }

    private Map<Integer, String> assign(ImportKind kind, List<String> cells) {
        record Match(int column, String key, int score) {
        }
        List<Match> matches = new ArrayList<>();
        for (int c = 0; c < cells.size(); c++) {
            String title = Column.norm(cells.get(c));
            if (title.isEmpty()) continue;
            for (Column field : fields.get(kind)) {
                int score = field.match(title);
                if (score > 0) matches.add(new Match(c, field.key(), score));
            }
        }
        matches.sort(Comparator.comparingInt(Match::score).reversed());
        Map<Integer, String> found = new HashMap<>();
        Set<String> taken = new HashSet<>();
        for (Match m : matches) {
            if (found.containsKey(m.column())) continue;
            String key = m.key();
            // "Téléphone" twice, or "Tél" then "Portable": the second is the second number.
            if (key.equals("phone") && taken.contains("phone") && !taken.contains("phone2")
                    && fields.get(kind).stream().anyMatch(f -> f.key().equals("phone2"))) key = "phone2";
            if (taken.add(key)) found.put(m.column(), key);
        }
        return found;
    }

    private double score(ImportKind kind, List<String> cells, Map<Integer, String> found, String hint) {
        long titles = cells.stream().filter(c -> !c.isBlank()).count();
        if (found.isEmpty() || (found.size() < 2 && titles > 1)) return 0;
        Set<String> keys = new HashSet<>(found.values());
        double score = 0;
        for (Map.Entry<Integer, String> e : found.entrySet()) {
            Column field = fields.get(kind).stream().filter(f -> f.key().equals(e.getValue())).findFirst().orElseThrow();
            boolean exact = field.match(Column.norm(cells.get(e.getKey()))) >= 1000;
            score += field.weight() * (exact ? 1 : 0.7);
        }
        score -= 0.3 * (titles - found.size());
        if (!essentials(kind, keys)) score -= 5;
        if (named(kind, hint)) score += 3;
        return score;
    }

    private static boolean essentials(ImportKind kind, Set<String> keys) {
        Predicate<String> has = keys::contains;
        return switch (kind) {
            case PATIENTS -> has.test("lastName") || has.test("firstName") || has.test("fullName");
            case APPOINTMENTS -> (has.test("date") || has.test("dateTime")) && (has.test("patient") || has.test("lastName") || has.test("patientCode"));
            case TREATMENTS -> has.test("name") && has.test("price");
            case STOCK -> has.test("name") && (has.test("quantity") || has.test("minimum") || has.test("unit") || has.test("purchasePrice"));
            case SUPPLIERS -> has.test("name");
        };
    }

    private static boolean named(ImportKind kind, String hint) {
        String n = Column.norm(hint.replace('_', ' '));
        return n.matches(switch (kind) {
            case PATIENTS -> ".*(patient|malade|client|contact|dossier|مرضي|مريض).*";
            case APPOINTMENTS -> ".*(rdv|rendez|agenda|appointment|calend|planning|موعد|مواعيد).*";
            case TREATMENTS -> ".*(tarif|acte|soin|treatment|prestation|honoraire|price|prix|علاج|اسعار).*";
            case STOCK -> ".*(stock|inventaire|inventory|article|produit|consommable|مخزون).*";
            case SUPPLIERS -> ".*(fournisseur|supplier|labo|vendor|مورد).*";
        });
    }

    /** "Total : 120", "Page 2/5", "Imprimé le…" under or between the lines of a printed list. */
    private static boolean footer(Line line) {
        List<String> filled = line.cells().stream().filter(c -> !c.isBlank()).toList();
        if (filled.isEmpty()) return true;
        String first = Column.norm(filled.get(0));
        if (first.matches("(total|totaux|sous total|المجموع)( .*)?") && filled.size() <= 4) return true;
        return filled.size() <= 2 && first.matches("(page|imprime|edite|exporte|printed|nombre de|genere)\\b.*(\\d.*)?") && String.join("", filled).matches(".*\\d.*");
    }

    // ── What a column holds, for a file without titles ──

    private enum Type { EMPTY, EMAIL, PHONE, CIN, DATE, MOMENT, TIME, SEX, NUMBER, NAME, TEXT }

    private static Type type(List<Line> data, int column) {
        List<String> values = data.stream().map(l -> l.cell(column)).filter(v -> !v.isBlank()).limit(80).toList();
        if (values.isEmpty()) return Type.EMPTY;
        if (most(values, v -> Values.email(v) != null)) return Type.EMAIL;
        if (most(values, v -> v.matches("(?i)[A-Z]{1,2}\\s?\\d{4,7}"))) return Type.CIN;
        if (most(values, v -> Values.phones(v).stream().anyMatch(p -> p.matches("(0|\\+)\\d{8,}")))) return Type.PHONE;
        if (most(values, v -> v.matches(".*\\d.*[/. -].*") && Values.date(v, false, true) != null)) {
            return most(values, v -> !Values.times(v).isEmpty()) ? Type.MOMENT : Type.DATE;
        }
        if (most(values, v -> v.length() < 16 && !Values.times(v).isEmpty())) return Type.TIME;
        if (most(values, v -> Values.sex(v) != null)) return Type.SEX;
        if (most(values, v -> Values.number(v) != null)) return Type.NUMBER;
        if (most(values, v -> v.length() <= 60 && v.matches("[\\p{L}\\p{M} .'’,-]+"))) return Type.NAME;
        return Type.TEXT;
    }

    private static boolean most(List<String> values, Predicate<String> test) {
        return values.stream().filter(test).count() >= Math.ceil(values.size() * 0.7);
    }

    private static ImportKind fromContent(Map<Integer, Type> types, String hint) {
        for (ImportKind kind : ImportKind.values()) {
            if (named(kind, hint)) return kind;
        }
        Set<Type> has = new HashSet<>(types.values());
        if (has.contains(Type.MOMENT) || (has.contains(Type.DATE) && has.contains(Type.TIME))) return ImportKind.APPOINTMENTS;
        if (has.contains(Type.NUMBER) && !has.contains(Type.PHONE) && !has.contains(Type.DATE) && !has.contains(Type.EMAIL)) return ImportKind.TREATMENTS;
        return ImportKind.PATIENTS;
    }

    private static Map<Integer, String> fromTypes(ImportKind kind, Map<Integer, Type> types) {
        Map<Integer, String> keys = new HashMap<>();
        Set<String> taken = new HashSet<>();
        List<Integer> names = types.keySet().stream().filter(c -> types.get(c) == Type.NAME).sorted().toList();
        boolean people = kind == ImportKind.PATIENTS || kind == ImportKind.APPOINTMENTS;
        if (people && names.size() >= 2) {
            keys.put(names.get(0), "lastName");
            keys.put(names.get(1), "firstName");
        } else if (people && names.size() == 1) {
            keys.put(names.get(0), kind == ImportKind.PATIENTS ? "fullName" : "patient");
        } else if (!people) {
            types.keySet().stream().sorted().filter(c -> types.get(c) == Type.NAME || types.get(c) == Type.TEXT).findFirst().ifPresent(c -> keys.put(c, "name"));
        }
        types.keySet().stream().sorted().filter(c -> !keys.containsKey(c)).forEach(c -> {
            String key = switch (types.get(c)) {
                case EMAIL -> kind == ImportKind.PATIENTS || kind == ImportKind.SUPPLIERS ? "email" : null;
                case PHONE -> kind == ImportKind.TREATMENTS || kind == ImportKind.STOCK ? null
                        : taken.contains("phone") && kind == ImportKind.PATIENTS ? "phone2" : "phone";
                case CIN -> kind == ImportKind.PATIENTS ? "cin" : null;
                case SEX -> kind == ImportKind.PATIENTS ? "gender" : null;
                case DATE -> kind == ImportKind.PATIENTS ? "dateOfBirth" : kind == ImportKind.APPOINTMENTS ? "date" : null;
                case MOMENT -> kind == ImportKind.APPOINTMENTS ? "dateTime" : null;
                case TIME -> kind == ImportKind.APPOINTMENTS ? "time" : null;
                case NUMBER -> kind == ImportKind.TREATMENTS ? "price" : kind == ImportKind.STOCK ? "quantity" : null;
                default -> null;
            };
            if (key != null && taken.add(key)) keys.put(c, key);
        });
        return keys;
    }
}
