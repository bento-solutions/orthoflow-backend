package com.orthoflow.dataimport.application.files;

import java.util.List;

/** A table found in a file: every cell as text, empty lines left out. */
public record Sheet(String name, List<Line> lines) {

    /** @param number the line's number in the file, so a message points at the line the person sees there */
    public record Line(int number, List<String> cells) {

        public String cell(int index) {
            return index < 0 || index >= cells.size() ? "" : cells.get(index);
        }

        boolean blank() {
            return cells.stream().allMatch(String::isBlank);
        }
    }
}
