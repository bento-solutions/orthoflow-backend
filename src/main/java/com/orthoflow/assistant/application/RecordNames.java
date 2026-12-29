package com.orthoflow.assistant.application;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * What each id the model read stands for, so that a change waiting for confirmation shows the
 * patient's name and not an id the person cannot check. Filled from what the API answered, never
 * from what the model wrote.
 */
final class RecordNames {

    private static final int MAX = 2000;
    private static final Pattern ID = Pattern.compile("^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$");

    private final Map<String, String> names = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MAX;
        }
    };

    static boolean isId(String s) {
        return ID.matcher(s).matches();
    }

    synchronized void put(String id, String name) {
        names.put(id, name);
    }

    synchronized String get(String id) {
        return names.get(id);
    }

    synchronized Map<String, String> all() {
        return new LinkedHashMap<>(names);
    }

    synchronized void learn(JsonNode value) {
        if (value == null) return;
        if (value.isObject()) {
            String id = value.path("id").asText("");
            String name = nameOf(value);
            if (isId(id) && name != null) names.put(id, name);
            // "practitionerId" beside "practitionerName"
            value.fields().forEachRemaining(e -> {
                if (!e.getKey().endsWith("Id") || !e.getValue().isTextual() || !isId(e.getValue().asText())) return;
                String beside = text(value, e.getKey().substring(0, e.getKey().length() - 2) + "Name");
                if (beside != null) names.putIfAbsent(e.getValue().asText(), beside);
            });
        }
        value.forEach(this::learn);
    }

    private static String nameOf(JsonNode o) {
        String patient = text(o, "patientName");
        String first = text(o, "firstName");
        String last = text(o, "lastName");
        if (first != null || last != null) {
            String full = ((first == null ? "" : first) + " " + (last == null ? "" : last)).strip();
            String born = text(o, "dateOfBirth");
            return born == null ? full : full + " (" + born + ")";
        }
        String at = text(o, "dateTime");
        if (patient != null && at != null) return patient + ", " + at.replace('T', ' ').replaceFirst("(\\d\\d:\\d\\d).*", "$1");
        for (String field : new String[]{"invoiceNumber", "quoteNumber", "title", "subject", "displayName", "nameFr", "name", "label", "originalName", "payee", "description"}) {
            String name = text(o, field);
            if (name != null) return patient == null ? name : name + ", " + patient;
        }
        return patient;
    }

    private static String text(JsonNode o, String field) {
        String s = o.path(field).asText("").strip();
        return s.isEmpty() || s.equals("null") ? null : s.length() > 120 ? s.substring(0, 120) + "…" : s;
    }
}
