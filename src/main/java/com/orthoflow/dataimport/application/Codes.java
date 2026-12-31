package com.orthoflow.dataimport.application;

import java.util.Locale;
import java.util.Set;

/** A short code for something the file gives none: "DETARTRAGE", then "DETARTRAGE-2". */
final class Codes {

    private Codes() {
    }

    static String free(String name, String otherwise, Set<String> taken) {
        String base = Column.norm(name).toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "-").replaceAll("^-|-$", "");
        if (base.length() < 2) base = otherwise;
        if (base.length() > 24) base = base.substring(0, 24).replaceAll("-$", "");
        String code = base;
        for (int i = 2; taken.contains(code); i++) code = base + "-" + i;
        return code;
    }
}
