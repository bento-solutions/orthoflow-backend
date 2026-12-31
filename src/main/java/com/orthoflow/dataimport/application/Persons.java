package com.orthoflow.dataimport.application;

import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** The clinic's patients, and those the file is about to add, found by number, ID card, or name. */
final class Persons {

    /** Someone known; the id is filled when a person from the file is recorded. */
    static final class Person {
        UUID id;
        /** The line of the file they come from, 0 when they were there before. */
        int line;
        String last;
        String first;
        LocalDate birth;
        String cin;
        String code;
        boolean archived;
        final Set<String> phones = new HashSet<>();

        String name() {
            return (last + " " + first).strip();
        }
    }

    private final Map<String, List<Person>> byName = new HashMap<>();
    private final Map<String, List<Person>> byWord = new HashMap<>();
    private final Map<String, Person> byCin = new HashMap<>();
    private final Map<String, Person> byCode = new HashMap<>();
    private final Map<String, Person> byEmail = new HashMap<>();

    static Persons of(JdbcTemplate jdbc, UUID practiceId) {
        Persons persons = new Persons();
        Map<UUID, List<String>> more = new HashMap<>();
        jdbc.query("SELECT patient_id, number FROM patient_phones WHERE practice_id = ?", rs -> {
            more.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>()).add(rs.getString(2));
        }, practiceId);
        jdbc.query("""
                SELECT id, last_name, first_name, date_of_birth, cin, patient_code, email, phone, guardian_phone,
                       deleted_at IS NOT NULL AS archived, merged_into_id IS NOT NULL OR anonymised_at IS NOT NULL AS gone
                FROM patients WHERE practice_id = ?""", rs -> {
            Person p = new Person();
            p.id = rs.getObject("id", UUID.class);
            p.last = rs.getString("last_name");
            p.first = rs.getString("first_name");
            p.birth = rs.getObject("date_of_birth", LocalDate.class);
            p.cin = rs.getString("cin");
            p.code = rs.getString("patient_code");
            p.archived = rs.getBoolean("archived");
            for (String phone : new String[] {rs.getString("phone"), rs.getString("guardian_phone")}) {
                if (phone != null && !phone.isBlank()) p.phones.add(Values.phoneKey(phone));
            }
            more.getOrDefault(p.id, List.of()).forEach(n -> p.phones.add(Values.phoneKey(n)));
            persons.add(p, rs.getString("email"), !rs.getBoolean("gone"));
        }, practiceId);
        return persons;
    }

    /** @param findable false for a file merged into another: its number is taken, nobody is looked up under it */
    void add(Person p, String email, boolean findable) {
        if (p.code != null) byCode.putIfAbsent(p.code.toLowerCase(Locale.ROOT), p);
        if (email != null) byEmail.putIfAbsent(email.toLowerCase(Locale.ROOT), p);
        if (p.cin != null && !p.cin.isBlank()) byCin.putIfAbsent(cinKey(p.cin), p);
        if (!findable) return;
        byName.computeIfAbsent(Values.nameKey(p.last, p.first), k -> new ArrayList<>()).add(p);
        for (String word : new HashSet<>(Values.words(p.name()))) byWord.computeIfAbsent(word, k -> new ArrayList<>()).add(p);
    }

    static String cinKey(String cin) {
        return cin.replaceAll("[^\\p{L}\\p{N}]", "").toUpperCase(Locale.ROOT);
    }

    Person byCin(String cin) {
        return byCin.get(cinKey(cin));
    }

    Person byCode(String code) {
        return byCode.get(code.strip().toLowerCase(Locale.ROOT));
    }

    Person byEmail(String email) {
        return byEmail.get(email.toLowerCase(Locale.ROOT));
    }

    List<Person> byName(String... parts) {
        String key = Values.nameKey(parts);
        return key.isEmpty() ? List.of() : byName.getOrDefault(key, List.of());
    }

    static boolean related(Person p, String... parts) {
        Set<String> words = new HashSet<>(Values.words(p.name()));
        return Values.words(String.join(" ", parts)).stream().anyMatch(words::contains);
    }

    /** People whose whole name is somewhere in a text such as "RDV Fatima Alaoui détartrage"; the longest names win. */
    List<Person> within(String text) {
        Set<String> words = new HashSet<>(Values.words(text));
        Set<Person> found = new HashSet<>();
        int longest = 2;
        for (String word : words) {
            for (Person p : byWord.getOrDefault(word, List.of())) {
                List<String> name = Values.words(p.name());
                if (name.size() < longest || !words.containsAll(name)) continue;
                if (name.size() > longest) found.clear();
                longest = name.size();
                found.add(p);
            }
        }
        return List.copyOf(found);
    }
}
