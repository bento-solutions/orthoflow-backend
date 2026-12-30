package com.orthoflow.assistant.application;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * One tool: an endpoint of the app's API, with what the model needs to use it well. Its arguments
 * come from the endpoint's own signature ({@link ToolSchemas}); this only adjusts them.
 */
final class ToolSpec {

    final String name;
    final boolean write;
    final String method;
    final String path;
    final String description;

    /** Sent on every call and not offered to the model. */
    final Map<String, String> fixed = new LinkedHashMap<>();
    /** The endpoint's name for an argument, and the clearer one the model sees. */
    final Map<String, String> renamed = new LinkedHashMap<>();
    final Map<String, String> hints = new LinkedHashMap<>();
    final Map<String, String[]> choices = new LinkedHashMap<>();
    final Set<String> hidden = new HashSet<>();
    final Set<String> required = new LinkedHashSet<>();
    /** A moment that has to be still to come: the model can get the year wrong, above all around the new year. */
    final Set<String> upcoming = new LinkedHashSet<>();
    /** The endpoint replaces the whole record: what the model leaves out is taken from this path first. */
    String mergeFrom;
    /** The least freedom at which a hands-free request runs it without asking; null: always asks. */
    Autonomy alone;
    /** The endpoint returns every patient's rows; the tool offers to keep one patient's. */
    boolean filterByPatient;

    private ToolSpec(String name, boolean write, String method, String path, String description) {
        this.name = name;
        this.write = write;
        this.method = method;
        this.path = path;
        this.description = description;
    }

    static ToolSpec read(String name, String path, String description) {
        return new ToolSpec(name, false, "GET", path, description);
    }

    static ToolSpec create(String name, String path, String description) {
        return new ToolSpec(name, true, "POST", path, description);
    }

    static ToolSpec update(String name, String path, String description) {
        return new ToolSpec(name, true, "PUT", path, description);
    }

    ToolSpec fix(String argument, String value) {
        fixed.put(argument, value);
        return this;
    }

    ToolSpec rename(String argument, String shown) {
        renamed.put(argument, shown);
        return this;
    }

    ToolSpec hint(String argument, String hint) {
        hints.put(argument, hint);
        return this;
    }

    ToolSpec choose(String argument, String... values) {
        choices.put(argument, values);
        return this;
    }

    ToolSpec hide(String... arguments) {
        hidden.addAll(Set.of(arguments));
        return this;
    }

    ToolSpec require(String... arguments) {
        required.addAll(java.util.List.of(arguments));
        return this;
    }

    ToolSpec upcoming(String argument) {
        upcoming.add(argument);
        return this;
    }

    ToolSpec merge() {
        mergeFrom = path;
        return this;
    }

    /** Easily put right, and seen by nobody outside the clinic. */
    ToolSpec alone() {
        alone = Autonomy.STANDARD;
        return this;
    }

    /** Reaches a patient, with a fixed wording, at the number on their file. */
    ToolSpec aloneWhenFull() {
        alone = Autonomy.FULL;
        return this;
    }

    ToolSpec filterByPatient() {
        filterByPatient = true;
        return this;
    }
}
