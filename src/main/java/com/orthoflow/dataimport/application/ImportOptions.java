package com.orthoflow.dataimport.application;

import java.util.List;
import java.util.Map;

/**
 * What the person chose on the check screen; every part may be absent.
 *
 * @param kind           what the file is, when Vocaldent took it for something else
 * @param sheet          which of the file's tables
 * @param mapping        column index to field, "" for a column to leave out
 * @param corrections    line number to field to text, typed over the file's
 * @param removed        lines taken out
 * @param swapNames      last names and first names were taken one for the other
 * @param createPatients for appointments: a patient who is not there yet gets a file
 * @param updateExisting for the price list: an act already there takes the file's price
 */
public record ImportOptions(ImportKind kind, Integer sheet, Map<Integer, String> mapping, Map<Integer, Map<String, String>> corrections,
                            List<Integer> removed, Boolean swapNames, Boolean createPatients, Boolean updateExisting) {

    public ImportOptions {
        corrections = corrections == null ? Map.of() : corrections;
        removed = removed == null ? List.of() : removed;
    }

    public boolean swap() {
        return Boolean.TRUE.equals(swapNames);
    }

    public boolean createsPatients() {
        return Boolean.TRUE.equals(createPatients);
    }

    public boolean updates() {
        return Boolean.TRUE.equals(updateExisting);
    }
}
