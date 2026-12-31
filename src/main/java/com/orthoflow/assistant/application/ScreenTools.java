package com.orthoflow.assistant.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Set;

/**
 * Tools carried out by the person's own browser on the screen they have open. They write nothing:
 * the browser refuses the buttons that save, send, delete or pay, which stay with the person. The one
 * exception is a consultation, which starts recording when the person asks for it, as its button does.
 * Each returns the new screen.
 */
final class ScreenTools {

    private ScreenTools() {
    }

    static final String ACT = "screen_act";
    static final String OPEN = "open_page";
    static final String SHOW = "document_show";
    static final String CONSULT = "consultation_start";
    static final Set<String> NAMES = Set.of(ACT, OPEN, SHOW, CONSULT);

    /** The parts of a patient's file, by the names the browser's address gives them. */
    private static final String[] TABS = {"summary", "chart", "visits", "imaging", "billing", "documents"};
    private static final String[] DOCUMENTS = {"QUOTE", "INVOICE", "PRESCRIPTION", "INSURANCE_FORM", "LAB_ORDER", "FILE", "TREATMENT_PLAN", "DENTAL_CHART"};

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

        ObjectNode open = parameters(definitions, OPEN, "Open a page of Vocaldent, a patient's file or an invoice. Returns the new screen.", "id");
        open.putObject("id").put("type", "string")
                .put("description", "A page id from the list given with the first request, \"patient:\" followed by a patient's id, or \"invoice:\" followed by an invoice's id");
        choices(open.putObject("tab").put("type", "string")
                .put("description", "For a patient's file, the part to open: visits holds appointments and consultations, imaging the X-rays and photos, "
                        + "billing the quotes, invoices and payments, documents the files and prescriptions. Left out: the summary"), TABS);

        ObjectNode show = parameters(definitions, SHOW, "Show a document on the person's screen, over the page: a quote, an invoice, a prescription, a care form, a lab slip, "
                + "a file or X-ray of the patient, their treatment plan or dental chart. It only shows it: nothing is sent. Returns the new screen.", "kind", "id");
        choices(show.putObject("kind").put("type", "string"), DOCUMENTS);
        show.putObject("id").put("type", "string").put("format", "uuid")
                .put("description", "The document's id, from the tool that lists it (patient_documents for FILE). For TREATMENT_PLAN and DENTAL_CHART, the patient's id");

        parameters(definitions, CONSULT, "Start a consultation for a patient: opens their file and starts recording it, as the Start consultation button does. "
                + "Only when the person asks to start it.", "patientId")
                .putObject("patientId").put("type", "string").put("format", "uuid");
    }

    private static void choices(ObjectNode field, String... values) {
        ArrayNode options = field.putArray("enum");
        for (String value : values) options.add(value);
    }

    /** Adds a tool and returns the {@code properties} of its arguments. */
    private static ObjectNode parameters(ArrayNode definitions, String name, String description, String... required) {
        ObjectNode parameters = definitions.addObject().put("type", "function").putObject("function")
                .put("name", name).put("description", description).putObject("parameters").put("type", "object");
        ArrayNode needed = parameters.putArray("required");
        for (String field : required) needed.add(field);
        return parameters.putObject("properties");
    }
}
