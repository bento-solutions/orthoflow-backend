package com.orthoflow.assistant.application;

import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.introspect.BeanPropertyDefinition;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.validation.Validator;
import jakarta.validation.metadata.ConstraintDescriptor;
import jakarta.validation.metadata.PropertyDescriptor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * JSON schemas for the tools, read from the API's own request classes and their validation
 * annotations, and the check of a call against them. Written once from the code rather than by hand
 * beside it, so a field added to a request is offered to the assistant and a removed one is not.
 */
final class ToolSchemas {

    /** "$2.id": the id returned by the second change queued in the same request. */
    static final Pattern REFERENCE = Pattern.compile("^\\$(\\d{1,2})(?:\\.([A-Za-z0-9_.]{1,60}))?$");
    private static final int MAX_DEPTH = 5;

    private final ObjectMapper json;
    private final Validator validator;

    ToolSchemas(ObjectMapper json, Validator validator) {
        this.json = json;
        this.validator = validator;
    }

    ObjectNode of(JavaType type) {
        return of(type, 0);
    }

    private ObjectNode of(JavaType type, int depth) {
        Class<?> c = type.getRawClass();
        ObjectNode schema = json.createObjectNode();
        if (c == UUID.class) return schema.put("type", "string").put("format", "uuid");
        if (c == LocalDate.class) return schema.put("type", "string").put("format", "date");
        if (c == OffsetDateTime.class) return schema.put("type", "string").put("format", "date-time");
        if (c == LocalTime.class) return schema.put("type", "string").put("format", "time");
        if (c == String.class) return schema.put("type", "string");
        if (c == boolean.class || c == Boolean.class) return schema.put("type", "boolean");
        if (c == int.class || c == Integer.class || c == long.class || c == Long.class || c == short.class || c == Short.class) {
            return schema.put("type", "integer");
        }
        if (c == BigDecimal.class || Number.class.isAssignableFrom(c) || c == double.class || c == float.class) {
            return schema.put("type", "number");
        }
        if (c.isEnum()) {
            ArrayNode values = schema.put("type", "string").putArray("enum");
            for (Object constant : c.getEnumConstants()) values.add(((Enum<?>) constant).name());
            return schema;
        }
        if (type.isCollectionLikeType()) {
            schema.put("type", "array").set("items", of(type.getContentType(), depth + 1));
            return schema;
        }
        schema.put("type", "object");
        if (type.isMapLikeType() || depth >= MAX_DEPTH) return schema;
        ObjectNode properties = schema.putObject("properties");
        ArrayNode required = json.createArrayNode();
        BeanDescription bean = json.getDeserializationConfig().introspect(type);
        for (BeanPropertyDefinition property : bean.findProperties()) {
            if (!property.couldDeserialize()) continue;
            ObjectNode child = of(property.getPrimaryType(), depth + 1);
            if (constrain(c, property.getInternalName(), child)) required.add(property.getName());
            properties.set(property.getName(), child);
        }
        if (!required.isEmpty()) schema.set("required", required);
        return schema;
    }

    /** Copies the validation annotations onto the schema; true when the field must be given. */
    private boolean constrain(Class<?> bean, String name, ObjectNode schema) {
        PropertyDescriptor property = validator.getConstraintsForClass(bean).getConstraintsForProperty(name);
        if (property == null) return false;
        boolean required = false;
        for (ConstraintDescriptor<?> constraint : property.getConstraintDescriptors()) {
            Map<String, Object> with = constraint.getAttributes();
            switch (constraint.getAnnotation().annotationType().getSimpleName()) {
                case "NotNull", "NotBlank", "NotEmpty" -> required = true;
                case "Size" -> {
                    if (schema.path("type").asText().equals("string") && (int) with.get("max") != Integer.MAX_VALUE) {
                        schema.put("maxLength", (int) with.get("max"));
                    }
                }
                case "Pattern" -> schema.put("pattern", (String) with.get("regexp"));
                case "Min" -> schema.put("minimum", (long) with.get("value"));
                case "Max" -> schema.put("maximum", (long) with.get("value"));
                case "DecimalMin" -> schema.put("minimum", new BigDecimal((String) with.get("value")));
                case "DecimalMax" -> schema.put("maximum", new BigDecimal((String) with.get("value")));
                default -> { }
            }
        }
        return required;
    }

    /** What is wrong with these arguments, in words the model can act on; null when nothing is. */
    static String check(JsonNode schema, JsonNode value, String at) {
        if (value.isTextual() && REFERENCE.matcher(value.asText()).matches()) return null;
        String where = at.isEmpty() ? "the arguments" : "\"" + at + "\"";
        switch (schema.path("type").asText()) {
            case "object" -> {
                if (!value.isObject()) return where + " must be an object";
                JsonNode properties = schema.path("properties");
                if (properties.isObject()) {
                    for (Iterator<Map.Entry<String, JsonNode>> it = value.fields(); it.hasNext(); ) {
                        Map.Entry<String, JsonNode> field = it.next();
                        String path = at.isEmpty() ? field.getKey() : at + "." + field.getKey();
                        if (!properties.has(field.getKey())) return "there is no argument \"" + path + "\"";
                        if (field.getValue().isNull()) continue;
                        String wrong = check(properties.get(field.getKey()), field.getValue(), path);
                        if (wrong != null) return wrong;
                    }
                }
                for (JsonNode name : schema.path("required")) {
                    JsonNode given = value.path(name.asText());
                    if (given.isMissingNode() || given.isNull() || (given.isTextual() && given.asText().isBlank())
                            || (given.isArray() && given.isEmpty())) {
                        return "\"" + (at.isEmpty() ? "" : at + ".") + name.asText() + "\" is required";
                    }
                }
                return null;
            }
            case "array" -> {
                if (!value.isArray()) return where + " must be a list";
                for (int i = 0; i < value.size(); i++) {
                    String wrong = check(schema.path("items"), value.get(i), at + "[" + i + "]");
                    if (wrong != null) return wrong;
                }
                return null;
            }
            case "boolean" -> {
                return value.isBoolean() || Set.of("true", "false").contains(value.asText()) ? null : where + " must be true or false";
            }
            case "integer", "number" -> {
                BigDecimal n;
                try {
                    n = new BigDecimal(value.asText().trim());
                } catch (NumberFormatException e) {
                    return where + " must be a number";
                }
                if (schema.has("minimum") && n.compareTo(schema.get("minimum").decimalValue()) < 0) {
                    return where + " must be at least " + schema.get("minimum").asText();
                }
                if (schema.has("maximum") && n.compareTo(schema.get("maximum").decimalValue()) > 0) {
                    return where + " must be at most " + schema.get("maximum").asText();
                }
                return null;
            }
            default -> {
                if (value.isContainerNode()) return where + " must be a text";
                return text(schema, value.asText(), where);
            }
        }
    }

    private static String text(JsonNode schema, String s, String where) {
        if (schema.has("enum")) {
            for (JsonNode option : schema.get("enum")) if (option.asText().equals(s)) return null;
            return where + " must be one of " + schema.get("enum");
        }
        try {
            switch (schema.path("format").asText()) {
                case "uuid" -> UUID.fromString(s);
                case "date" -> LocalDate.parse(s);
                case "date-time" -> OffsetDateTime.parse(s);
                case "time" -> LocalTime.parse(s);
                default -> { }
            }
        } catch (RuntimeException e) {
            return where + switch (schema.path("format").asText()) {
                case "uuid" -> " must be an id you read with a tool";
                case "date" -> " must be a date, YYYY-MM-DD";
                case "time" -> " must be a time, HH:MM";
                default -> " must be a date and time with its offset, like 2027-01-15T10:30:00+00:00";
            };
        }
        if (schema.has("maxLength") && s.length() > schema.get("maxLength").asInt()) {
            return where + " is longer than " + schema.get("maxLength").asInt() + " characters";
        }
        if (schema.has("pattern") && !s.isEmpty() && !Pattern.compile(schema.get("pattern").asText()).matcher(s).find()) {
            return where + " does not have the right format (" + schema.get("pattern").asText() + ")";
        }
        return null;
    }
}
