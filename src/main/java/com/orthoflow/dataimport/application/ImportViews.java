package com.orthoflow.dataimport.application;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** What the import tells the screen. */
public final class ImportViews {

    private ImportViews() {
    }

    @Schema(name = "ImportField", requiredProperties = {"key", "label", "required"})
    public record Field(String key, String label, boolean required) {
    }

    /** @param allowed false when this person could not add these records by hand either */
    @Schema(name = "ImportKindInfo", requiredProperties = {"kind", "allowed", "fields"})
    public record KindInfo(ImportKind kind, boolean allowed, List<Field> fields) {
    }

    @Schema(name = "ImportSheet", requiredProperties = {"index", "name", "lines"})
    public record SheetInfo(int index, String name, int lines) {
    }

    /**
     * @param field    the field it fills, null when it is not used
     * @param guessed  worked out from what the column holds, not from its title
     * @param reserved only a doctor may bring this in
     */
    @Schema(name = "ImportFileColumn", requiredProperties = {"index", "title", "samples", "guessed", "reserved"})
    public record FileColumn(int index, String title, List<String> samples, String field, boolean guessed, boolean reserved) {
    }

    @Schema(name = "ImportMessage", requiredProperties = {"blocking", "text"})
    public record Message(String field, boolean blocking, String text) {
    }

    /**
     * @param values as it will be recorded
     * @param raw    as the file has it, to correct
     */
    @Schema(name = "ImportCheckedLine", requiredProperties = {"number", "status", "values", "raw", "messages"})
    public record CheckedLine(int number, Draft.Status status, Map<String, String> values, Map<String, String> raw, List<Message> messages) {
    }

    /** @param warnings lines that will be recorded with something left out */
    @Schema(name = "ImportCounts", requiredProperties = {"total", "ready", "update", "exists", "problem", "removed", "warnings"})
    public record Counts(int total, int ready, int update, int exists, int problem, int removed, int warnings) {
    }

    /**
     * @param sure            the titles say what the file is; otherwise the screen asks
     * @param missingPatients visits whose patient is not in the clinic yet
     * @param priceChanges    acts already in the price list at another price
     * @param lines           the lines worth showing: the problems first, not all of a long file
     */
    @Schema(name = "ImportCheck", requiredProperties = {"kind", "sure", "titled", "sheet", "sheets", "columns", "fields", "counts", "missingPatients", "priceChanges", "lines"})
    public record Check(ImportKind kind, boolean sure, boolean titled, int sheet, List<SheetInfo> sheets, List<FileColumn> columns, List<Field> fields,
                        Counts counts, int missingPatients, int priceChanges, List<CheckedLine> lines) {
    }

    /**
     * @param failedLines lines that could not be saved for a reason the check did not see
     * @param undoable    this person may take it back
     */
    @Schema(name = "ImportJob", requiredProperties = {"id", "kind", "fileName", "status", "total", "created", "updated", "existing", "leftOut", "failed", "failedLines",
            "startedAt", "undoable"})
    public record Job(@NotNull UUID id, ImportKind kind, String fileName, JobStatus status, int total, int created, int updated, int existing, int leftOut, int failed,
                      List<Integer> failedLines, String startedBy, OffsetDateTime startedAt, OffsetDateTime finishedAt, OffsetDateTime undoneAt, Integer undoneRemoved,
                      Integer undoneKept, boolean undoable) {
    }

    public enum JobStatus { RUNNING, DONE, INTERRUPTED, UNDONE }
}
