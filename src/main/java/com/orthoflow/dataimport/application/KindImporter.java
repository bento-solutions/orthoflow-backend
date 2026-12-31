package com.orthoflow.dataimport.application;

import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** One kind of list: its fields, who may import it, and how a line becomes a record. */
public interface KindImporter {

    /**
     * @param firstNameFirst the whole-name column says "Prénom et nom"
     * @param monthFirst     the date columns written the American way
     */
    record Context(UUID practiceId, UUID userId, ZoneId zone, ImportOptions options, boolean firstNameFirst, Set<String> monthFirst) {
    }

    ImportKind kind();

    List<Column> columns();

    /** An example for the template, by the order of {@link #columns()}. */
    List<String> example();

    boolean allowed();

    /** Fields this person may not fill: shown as set aside for the doctor, never dropped in silence. */
    default Set<String> reserved() {
        return Set.of();
    }

    /** Settles every line against what the clinic has and against the lines before it. Writes nothing. */
    void prepare(List<Draft> drafts, Context context);
}
