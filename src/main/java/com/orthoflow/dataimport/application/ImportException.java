package com.orthoflow.dataimport.application;

import java.util.List;

/** Something a person has to be told, as a code of {@link ImportText} and what goes into its sentence. */
public class ImportException extends RuntimeException {

    private final String code;
    private final transient Object[] args;

    public ImportException(String code, Object... args) {
        super(code + (args.length == 0 ? "" : " " + List.of(args)), null, false, false);
        this.code = code;
        this.args = args;
    }

    public String code() {
        return code;
    }

    public Object[] args() {
        return args == null ? new Object[0] : args;
    }
}
