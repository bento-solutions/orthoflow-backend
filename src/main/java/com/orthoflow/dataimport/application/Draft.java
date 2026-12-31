package com.orthoflow.dataimport.application;

import com.orthoflow.dataimport.application.files.Sheet.Line;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One line of the file as it would be recorded: read, tidied and compared with what the clinic already has,
 * before anything is written. The same drafts are shown on screen and then recorded, so what a person
 * saw is what they get.
 */
public final class Draft {

    public enum Status {
        /** Will be added. */
        READY,
        /** Changes something already there. */
        UPDATE,
        /** Already there, or repeated in the file: left alone. */
        EXISTS,
        /** Cannot be recorded until someone fixes it. */
        PROBLEM,
        /** Taken out by the person. */
        REMOVED,
        /** Not an item: a heading inside the list. */
        HEADING
    }

    public enum Record { PATIENT, APPOINTMENT, TREATMENT, STOCK_ITEM, SUPPLIER }

    /** @param field the column it is about, or null */
    public record Issue(boolean blocking, String field, String code, Object... args) {
    }

    /** @param previous what an updated record held, kept to undo it */
    public record Written(Record type, UUID id, boolean created, String previous) {
    }

    /** Records the line, in a transaction of its own. */
    public interface Action {
        List<Written> run();
    }

    private final Line line;
    private final Map<String, String> raw;
    private final Map<String, String> shown = new LinkedHashMap<>();
    private final List<Issue> issues = new ArrayList<>();
    private Status status = Status.READY;
    private Action action;
    private Runnable failure;

    /** @param raw the cells by field, as written in the file or corrected on screen */
    public Draft(Line line, Map<String, String> raw) {
        this.line = line;
        this.raw = raw;
    }

    public Line line() {
        return line;
    }

    public int number() {
        return line.number();
    }

    public Map<String, String> raw() {
        return raw;
    }

    /** The field's text, "" when the line has none. */
    public String get(String key) {
        return raw.getOrDefault(key, "");
    }

    public boolean has(String key) {
        return !get(key).isBlank();
    }

    public void show(String key, Object value) {
        if (value != null && !value.toString().isBlank()) shown.put(key, value.toString());
    }

    public Map<String, String> shown() {
        return shown;
    }

    public void warn(String field, String code, Object... args) {
        issues.add(new Issue(false, field, code, args));
    }

    public void problem(String field, String code, Object... args) {
        issues.add(new Issue(true, field, code, args));
        status = Status.PROBLEM;
    }

    public void exists(String code, Object... args) {
        issues.add(new Issue(false, null, code, args));
        status = Status.EXISTS;
    }

    public void set(Status status) {
        this.status = status;
    }

    public List<Issue> issues() {
        return issues;
    }

    public Status status() {
        return status;
    }

    public void action(Action action) {
        this.action = action;
    }

    public Action action() {
        return action;
    }

    /** What to take back when recording fails: something shared with later lines that was not saved after all. */
    public void onFailure(Runnable undo) {
        this.failure = undo;
    }

    void failed() {
        if (failure != null) failure.run();
    }

    /** The text of a field, cut to what the record holds. */
    public String text(String key, Column column, int max) {
        String v = get(key);
        if (v.length() > max) warn(key, "tooLong", column);
        return v.isBlank() ? null : Values.cut(v, max);
    }
}
