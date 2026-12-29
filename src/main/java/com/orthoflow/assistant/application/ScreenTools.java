package com.orthoflow.assistant.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Set;

/**
 * Tools carried out by the person's own browser on the screen they have open. They write nothing:
 * the browser refuses the buttons that save, send, delete or pay, which stay with the person. Each
 * returns the new screen.
 */
final class ScreenTools {

    private ScreenTools() {
    }

    static final String ACT = "screen_act";
    static final String OPEN = "open_page";
    static final Set<String> NAMES = Set.of(ACT, OPEN);

    static void addTo(ArrayNode definitions, ObjectMapper json) {
        ObjectNode act = parameters(definitions, ACT, "Work the screen the person has open, by the ids of the latest screen: fill fields, choose options, "
                + "tick boxes and press buttons, in order. Buttons marked [locked] save, send, delete or pay: they are refused, the person "
                + "presses them. Returns what was done, what was refused and the new screen; ids change after every call.", "actions");
        ObjectNode action = act.putObject("actions").put("type", "array").putObject("items").put("type", "object");
        ObjectNode fields = action.putObject("properties");
        fields.putObject("do").put("type", "string")
                .put("description", "fill (type into a field), choose (pick an option), check (true or false for a tick box or switch), press (a button, tab or link)")
                .putArray("enum").add("fill").add("choose").add("check").add("press");
        fields.putObject("id").put("type", "string").put("description", "The item's id on the latest screen: f3, b2…");
        fields.putObject("value").put("type", "string")
                .put("description", "For fill: the text (dates YYYY-MM-DD, numbers like 1250.50). For choose: the option's text. For check: true or false.");
        action.putArray("required").add("do").add("id");

        parameters(definitions, OPEN, "Open a page of Vocaldent. Returns the new screen.", "id")
                .putObject("id").put("type", "string")
                .put("description", "A page id from the list given with the first request, or \"patient:\" followed by a patient's id");
    }

    /** Adds a tool and returns the {@code properties} of its arguments. */
    private static ObjectNode parameters(ArrayNode definitions, String name, String description, String required) {
        ObjectNode parameters = definitions.addObject().put("type", "function").putObject("function")
                .put("name", name).put("description", description).putObject("parameters").put("type", "object");
        parameters.putArray("required").add(required);
        return parameters.putObject("properties");
    }
}
