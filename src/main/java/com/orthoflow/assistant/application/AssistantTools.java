package com.orthoflow.assistant.application;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.validation.Validator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.MethodParameter;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ValueConstants;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The tools the model may call. Each is an endpoint of the API ({@link ToolCatalogue}), bound to its
 * controller method when the application starts to learn its arguments, and called over
 * {@link AssistantApi} as the person who asked.
 */
@Slf4j
@Component
public class AssistantTools implements SmartInitializingSingleton {

    /** What one result may take of the conversation. */
    static final int MAX_RESULT_CHARS = 24_000;
    private static final String FILE_ID = "fileId";
    /** Of no use to an answer: they only cost tokens. */
    private static final Set<String> NOISE = Set.of("version", "photoFileId", "color", "typeColor", "practitionerColor", "sha256",
            "storageKey", "pageable", "sort", "displayOrder");

    /** A moment as the API gives it: in UTC. */
    private static final Pattern UTC_MOMENT = Pattern.compile("^\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d(:\\d\\d(\\.\\d+)?)?Z$");
    private static final Pattern MOMENT = Pattern.compile("^\\d{4}-\\d\\d-\\d\\dT[0-9:.]+(Z|[+-]\\d\\d:\\d\\d)$");

    private static final Duration SLOT_UNDER_WAY = Duration.ofMinutes(15);

    private enum In { PATH, QUERY, BODY, FILE }

    private record Tool(ToolSpec spec, ObjectNode schema, Map<String, In> arguments) {
    }

    /**
     * @param content what the model is told
     * @param value   the whole answer, for "$N.id" references and the names shown to the person
     */
    public record Result(boolean ok, String content, JsonNode value) {
        static Result error(String message) {
            return new Result(false, "Error: " + message, null);
        }
    }

    private final RequestMappingHandlerMapping handlers;
    private final AssistantApi api;
    private final ObjectMapper json;
    private final ToolSchemas schemas;
    private final Map<String, Tool> tools = new LinkedHashMap<>();
    private final List<String> unbound = new ArrayList<>();

    public AssistantTools(@Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping handlers, AssistantApi api,
                          ObjectMapper json, Validator validator) {
        this.handlers = handlers;
        this.api = api;
        this.json = json;
        this.schemas = new ToolSchemas(json, validator);
    }

    @Override
    public void afterSingletonsInstantiated() {
        for (ToolSpec spec : ToolCatalogue.TOOLS) {
            try {
                tools.put(spec.name, bind(spec, handler(spec)));
            } catch (RuntimeException e) {
                // One endpoint renamed must not take the clinic's application down; a test fails on it.
                log.error("Assistant tool {} is not available: {}", spec.name, e.getMessage());
                unbound.add(spec.name + ": " + e.getMessage());
            }
        }
    }

    /** Tools whose endpoint is gone or changed. */
    List<String> unbound() {
        return unbound;
    }

    boolean reads(String name) {
        return tools.containsKey(name) && !tools.get(name).spec.write;
    }

    boolean writes(String name) {
        return tools.containsKey(name) && tools.get(name).spec.write;
    }

    /** Whether a hands-free request may make this change without asking, in a clinic that allows {@code allowed}. */
    boolean runsAlone(String name, JsonNode arguments, Autonomy allowed) {
        Autonomy needed = tools.get(name).spec.alone;
        // Booking over an absence is the person's call, however much the clinic allows.
        return needed != null && allowed.compareTo(needed) >= 0 && !arguments.path("ignoreBlocks").asBoolean(false);
    }

    /** Whether this change sends something to a patient. */
    boolean reachesPatient(String name) {
        return tools.get(name).spec.alone == Autonomy.FULL;
    }

    /** Every tool, always in the same order, so the model's cache of them stays warm. */
    ArrayNode definitions() {
        ArrayNode out = json.createArrayNode();
        tools.values().forEach(t -> out.addObject().put("type", "function").putObject("function")
                .put("name", t.spec.name)
                .put("description", t.spec.write ? t.spec.description + " (A change: queued for the person to confirm.)" : t.spec.description)
                .set("parameters", t.schema));
        return out;
    }

    /** What is wrong with a call, or null. */
    String check(String name, JsonNode arguments) {
        return ToolSchemas.check(tools.get(name).schema, arguments, "");
    }

    /** @param zone the clinic's: every time in the result is given in it */
    Result call(String name, String argumentsJson, String token, ZoneId zone) {
        JsonNode arguments;
        try {
            arguments = argumentsJson == null || argumentsJson.isBlank() ? json.createObjectNode() : json.readTree(argumentsJson);
        } catch (Exception e) {
            return Result.error("the arguments were not valid JSON");
        }
        return call(name, arguments, token, zone);
    }

    Result call(String name, JsonNode arguments, String token, ZoneId zone) {
        Tool tool = tools.get(name);
        if (tool == null) return Result.error("there is no tool called " + name);
        String wrong = ToolSchemas.check(tool.schema, arguments, "");
        if (wrong != null) return Result.error(wrong);
        try {
            AssistantApi.Reply reply = send(tool, arguments, token);
            if (!reply.ok()) {
                return Result.error(reply.status() == 403 ? "this person's role does not allow it" : reply.error());
            }
            JsonNode value = tool.spec.filterByPatient && arguments.hasNonNull("patientId")
                    ? keepPatient(reply.body(), arguments.get("patientId").asText()) : reply.body();
            // Converted once, here: the model and the names on the confirmation card then say the same hour.
            value = local(value, zone);
            return new Result(true, content(value), value);
        } catch (AssistantException e) {
            if (e.getCode() == AssistantException.Code.STOPPED) throw e;
            return Result.error(e.getMessage());
        }
    }

    // ── Calling ──

    private AssistantApi.Reply send(Tool tool, JsonNode arguments, String token) {
        ToolSpec spec = tool.spec;
        String path = spec.path;
        Map<String, String> query = new LinkedHashMap<>();
        ObjectNode body = json.createObjectNode();
        String fileId = null;
        for (Map.Entry<String, In> argument : tool.arguments.entrySet()) {
            String name = argument.getKey();
            JsonNode value = spec.fixed.containsKey(name) ? json.getNodeFactory().textNode(spec.fixed.get(name))
                    : arguments.get(spec.renamed.getOrDefault(name, name));
            if (value == null || value.isNull()) continue;
            switch (argument.getValue()) {
                case PATH -> path = path.replace("{" + name + "}", segment(value.asText()));
                case QUERY -> query.put(name, value.isArray() ? join(value) : value.asText());
                case BODY -> body.set(name, value);
                case FILE -> fileId = value.asText();
            }
        }
        if (fileId != null) {
            return api.upload(token, path, query, api.download(token, "/files/" + segment(fileId), AssistantFiles.MAX_BYTES));
        }
        if (spec.mergeFrom != null) {
            AssistantApi.Reply current = api.send(token, "GET", path, Map.of(), null);
            if (!current.ok()) return current;
            ObjectNode merged = known(tool, current.body());
            merged.setAll(body);
            body = merged;
        }
        boolean hasBody = tool.arguments.containsValue(In.BODY);
        return api.send(token, spec.method, path, query, hasBody ? body : null);
    }

    /** An id comes from the model: it is one path segment, whatever it contains. */
    private static String segment(String value) {
        return java.net.URLEncoder.encode(value, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20").replace(".", "%2E");
    }

    private static String join(JsonNode values) {
        List<String> out = new ArrayList<>();
        values.forEach(v -> out.add(v.asText()));
        return String.join(",", out);
    }

    /** The record as it is, reduced to what the update endpoint takes. */
    private ObjectNode known(Tool tool, JsonNode record) {
        ObjectNode out = json.createObjectNode();
        for (Map.Entry<String, In> argument : tool.arguments.entrySet()) {
            String name = argument.getKey();
            if (argument.getValue() != In.BODY || !record.hasNonNull(name)) continue;
            // Hidden arguments are kept too: an update must not blank what the model is not shown.
            JsonNode schema = tool.schema.path("properties").path(spec(tool, name));
            out.set(name, schema.isMissingNode() ? record.get(name) : only(schema, record.get(name)));
        }
        return out;
    }

    private static String spec(Tool tool, String name) {
        return tool.spec.renamed.getOrDefault(name, name);
    }

    private JsonNode only(JsonNode schema, JsonNode value) {
        if (value.isArray()) {
            ArrayNode out = json.createArrayNode();
            value.forEach(v -> out.add(only(schema.path("items"), v)));
            return out;
        }
        if (value.isObject() && schema.path("properties").isObject()) {
            ObjectNode out = json.createObjectNode();
            schema.get("properties").fieldNames().forEachRemaining(n -> {
                if (value.hasNonNull(n)) out.set(n, only(schema.get("properties").get(n), value.get(n)));
            });
            return out;
        }
        return value;
    }

    // ── Results ──

    private JsonNode keepPatient(JsonNode rows, String patientId) {
        ArrayNode out = json.createArrayNode();
        rows.forEach(row -> {
            if (row.path("patientId").asText().equals(patientId)) out.add(row);
        });
        return out;
    }

    private String content(JsonNode value) {
        if (value == null || value.isNull() || value.isMissingNode()) return "Done.";
        String text = String.valueOf(slim(value));
        return text.length() <= MAX_RESULT_CHARS ? text : text.substring(0, MAX_RESULT_CHARS)
                + "… (cut: " + text.length() + " characters in all. Narrow the request: a search, a shorter period, a smaller page.)";
    }

    private JsonNode slim(JsonNode value) {
        if (value.isArray()) {
            ArrayNode out = json.createArrayNode();
            value.forEach(v -> out.add(slim(v)));
            return out;
        }
        if (value.isObject()) {
            ObjectNode out = json.createObjectNode();
            value.fields().forEachRemaining(e -> {
                JsonNode v = e.getValue();
                if (v.isNull() || NOISE.contains(e.getKey()) || (v.isTextual() && v.asText().isEmpty()) || (v.isArray() && v.isEmpty())) return;
                out.set(e.getKey(), slim(v));
            });
            return out;
        }
        return value;
    }

    /** Every moment in the clinic's zone: left in UTC, the hour is read as it stands and the person is told the wrong one. */
    private JsonNode local(JsonNode value, ZoneId zone) {
        if (value == null) return null;
        if (value.isArray()) {
            ArrayNode out = json.createArrayNode();
            value.forEach(v -> out.add(local(v, zone)));
            return out;
        }
        if (value.isObject()) {
            ObjectNode out = json.createObjectNode();
            value.fields().forEachRemaining(e -> out.set(e.getKey(), local(e.getValue(), zone)));
            return out;
        }
        if (value.isTextual() && UTC_MOMENT.matcher(value.asText()).matches()) {
            return json.getNodeFactory().textNode(Instant.parse(value.asText()).atZone(zone).truncatedTo(ChronoUnit.MINUTES)
                    .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        }
        return value;
    }

    /** A time whose offset is not the clinic's on that day would be booked at another hour than the one meant. */
    static String wrongOffset(JsonNode value, ZoneId zone) {
        if (value.isTextual() && MOMENT.matcher(value.asText()).matches()) {
            try {
                OffsetDateTime at = OffsetDateTime.parse(value.asText());
                ZoneOffset clinic = at.toLocalDateTime().atZone(zone).getOffset();
                return clinic.equals(at.getOffset()) ? null : value.asText() + " does not have the clinic's offset, which is "
                        + (clinic.equals(ZoneOffset.UTC) ? "+00:00" : clinic.getId()) + " at that time";
            } catch (DateTimeParseException e) {
                return value.asText() + " is not a date and time";
            }
        }
        for (JsonNode child : value) {
            String wrong = wrongOffset(child, zone);
            if (wrong != null) return wrong;
        }
        return null;
    }

    /**
     * Refuses a visit before now, which the person may not notice on the card and never sees when they speak.
     * The slot under way still counts as to come: someone who walks in is booked a few minutes after it began.
     * People still record past visits themselves, on the agenda.
     */
    String inThePast(String name, JsonNode arguments, ZonedDateTime now) {
        for (String argument : tools.get(name).spec.upcoming) {
            String value = arguments.path(argument).asText("");
            if (!MOMENT.matcher(value).matches()) continue; // not given, or refused already
            OffsetDateTime at = OffsetDateTime.parse(value);
            if (at.toInstant().isBefore(now.minus(SLOT_UNDER_WAY).toInstant())) {
                return argument + " " + value + " is in the past: it is now " + now.truncatedTo(ChronoUnit.MINUTES).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                        + ". A date said without a year is the next one to come; if a past visit is really meant, tell the person to add it on the agenda";
            }
        }
        return null;
    }

    // ── Binding to the endpoints ──

    private HandlerMethod handler(ToolSpec spec) {
        for (Map.Entry<RequestMappingInfo, HandlerMethod> e : handlers.getHandlerMethods().entrySet()) {
            RequestMappingInfo info = e.getKey();
            if (info.getPatternValues().contains(spec.path)
                    && info.getMethodsCondition().getMethods().contains(RequestMethod.valueOf(spec.method))) {
                return e.getValue();
            }
        }
        throw new IllegalStateException("no endpoint answers " + spec.method + " " + spec.path);
    }

    private Tool bind(ToolSpec spec, HandlerMethod handler) {
        ObjectNode schema = json.createObjectNode().put("type", "object");
        ObjectNode properties = schema.putObject("properties");
        Set<String> required = new java.util.LinkedHashSet<>();
        Map<String, In> arguments = new LinkedHashMap<>();
        for (MethodParameter p : handler.getMethodParameters()) {
            p.initParameterNameDiscovery(new org.springframework.core.DefaultParameterNameDiscoverer());
            JavaType type = json.constructType(p.getGenericParameterType());
            if (p.hasParameterAnnotation(PathVariable.class)) {
                String name = named(p.getParameterAnnotation(PathVariable.class).value(), p);
                add(spec, properties, required, arguments, name, In.PATH, schemas.of(type), true);
            } else if (MultipartFile.class.isAssignableFrom(p.getParameterType())) {
                add(spec, properties, required, arguments, FILE_ID, In.FILE, json.createObjectNode().put("type", "string").put("format", "uuid")
                        .put("description", "The fileId of the attached file"), true);
            } else if (p.hasParameterAnnotation(RequestParam.class)) {
                RequestParam param = p.getParameterAnnotation(RequestParam.class);
                boolean optional = !param.required() || !ValueConstants.DEFAULT_NONE.equals(param.defaultValue());
                add(spec, properties, required, arguments, named(param.value(), p), In.QUERY, schemas.of(type), !optional);
            } else if (Pageable.class.isAssignableFrom(p.getParameterType())) {
                add(spec, properties, required, arguments, "page", In.QUERY, json.createObjectNode().put("type", "integer").put("description", "From 0"), false);
                add(spec, properties, required, arguments, "size", In.QUERY, json.createObjectNode().put("type", "integer").put("description", "Rows per page, 25 is plenty"), false);
            } else if (p.hasParameterAnnotation(RequestBody.class)) {
                ObjectNode body = schemas.of(type);
                Set<String> needed = new HashSet<>();
                body.path("required").forEach(n -> needed.add(n.asText()));
                body.path("properties").fields().forEachRemaining(e ->
                        add(spec, properties, required, arguments, e.getKey(), In.BODY, (ObjectNode) e.getValue(), needed.contains(e.getKey())));
            }
        }
        if (spec.filterByPatient) {
            properties.putObject("patientId").put("type", "string").put("format", "uuid").put("description", "Keep only this patient's");
        }
        for (Set<String> names : List.of(spec.hints.keySet(), spec.choices.keySet(), spec.hidden, spec.required, spec.renamed.keySet(), spec.fixed.keySet())) {
            for (String name : names) {
                if (!arguments.containsKey(name) && properties.findValue(name) == null) {
                    throw new IllegalStateException(spec.method + " " + spec.path + " has no argument " + name);
                }
            }
        }
        // A hint on a nested field (a line's code) reaches it wherever it is.
        spec.hints.forEach((name, hint) -> {
            JsonNode at = properties.findValue(spec.renamed.getOrDefault(name, name));
            if (at instanceof ObjectNode o) o.put("description", hint);
        });
        if (!required.isEmpty()) required.forEach(schema.withArray("required")::add);
        return new Tool(spec, schema, arguments);
    }

    private void add(ToolSpec spec, ObjectNode properties, Set<String> required, Map<String, In> arguments, String name, In in,
                     ObjectNode schema, boolean needed) {
        arguments.put(name, in);
        if (needed && spec.mergeFrom == null && spec.hidden.contains(name)) {
            throw new IllegalStateException(spec.method + " " + spec.path + " needs " + name + ", which is hidden");
        }
        if (spec.hidden.contains(name) || spec.fixed.containsKey(name)) return;
        String shown = spec.renamed.getOrDefault(name, name);
        if (spec.choices.containsKey(name)) {
            ArrayNode values = schema.putArray("enum");
            for (String value : spec.choices.get(name)) values.add(value);
        }
        properties.set(shown, schema);
        // An update that fills in the rest itself only needs to know which record.
        if (spec.required.contains(name) || (needed && (spec.mergeFrom == null || in == In.PATH))) required.add(shown);
    }

    private static String named(String declared, MethodParameter p) {
        return declared.isEmpty() ? p.getParameterName() : declared;
    }
}
