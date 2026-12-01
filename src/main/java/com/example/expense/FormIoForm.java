package com.example.expense;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * A Form.io design read by the server, so the design is the ONLY description of a task form:
 * the browser draws it with Form.io, and the server checks submissions against the same JSON.
 *
 * What the server reads from each input component (found by its key = "Property Name" in the builder):
 *   type             textfield, textarea, email, phoneNumber, url, datetime -> text
 *                    number, currency                                     -> number (whole number if decimalLimit is 0)
 *                    checkbox                                             -> yes/no
 *                    radio, select                                        -> by "dataType" (boolean, number, else text),
 *                                                                            and the value must be one of the listed ones
 *   disabled         read-only: shown, never accepted from a submission
 *   validate         required, minLength, maxLength, min, max, pattern, json (a JSONLogic rule, see JsonLogic)
 *
 * Anything the server can't check the same way the browser does is reported by problems(), and such a design
 * can't be saved: custom JavaScript (validation, conditions, calculated values), conditional show/hide,
 * multiple values, and other input types (file, data grid, ...). Layout components (panel, columns, ...) are fine.
 */
public final class FormIoForm {

    public enum Kind { TEXT, NUMBER, INTEGER, BOOLEAN }

    /** One input field of the design. allowedValues: null = any value. rule: JSONLogic, or null. */
    public record Field(String key, String label, String type, Kind kind, boolean editable, boolean required,
                        List<String> allowedValues, Integer minLength, Integer maxLength, Double min, Double max,
                        Pattern pattern, JsonNode rule) {}

    private static final Set<String> TEXT_TYPES = Set.of("textfield", "textarea", "email", "phoneNumber", "url", "datetime");
    private static final Set<String> NUMBER_TYPES = Set.of("number", "currency");
    private static final Set<String> CHOICE_TYPES = Set.of("radio", "select");
    private static final Set<String> CONTAINERS = Set.of("components", "columns", "rows");

    /** validate.* settings the server checks */
    private static final Set<String> CHECKED_SETTINGS = Set.of("required", "minLength", "maxLength", "min", "max", "pattern", "json");
    /** validate.* settings that are display-only or that the builder adds with harmless defaults */
    private static final Set<String> IGNORED_SETTINGS = Set.of(
            "customPrivate", "customMessage", "strictDateValidation", "step", "integer", "onlyAvailableItems", "multiple");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Map<String, Field> fields = new LinkedHashMap<>();
    private final List<String> problems = new ArrayList<>();

    private FormIoForm() {}

    public static FormIoForm parse(JsonNode schema) {
        FormIoForm form = new FormIoForm();
        if (schema == null || !schema.path("components").isArray()) {
            form.problems.add("not a Form.io schema: 'components' array missing");
            return form;
        }
        form.walk(schema.get("components"));
        return form;
    }

    /** Input fields by key, in form order */
    public Map<String, Field> fields() {
        return Collections.unmodifiableMap(fields);
    }

    /** Keys a user may fill in (not Disabled) */
    public List<String> editableKeys() {
        return fields.values().stream().filter(Field::editable).map(Field::key).toList();
    }

    /** Why the server can't fully check this design; empty = OK */
    public List<String> problems() {
        return Collections.unmodifiableList(problems);
    }

    // ---------------------------------------------------------------- checking a submission

    /**
     * Checks a submission and returns the values to store, converted by field type (only editable fields, empty ones left out).
     *
     * @param submitted what the user sent: only editable keys are allowed
     * @param current   the current values of the form's fields (process variables); JSONLogic rules see
     *                  these together with the submitted values, as the browser does
     * @throws FormValidationException with every problem found
     */
    public Map<String, Object> validate(Map<String, ?> submitted, Map<String, ?> current) {
        if (!problems.isEmpty()) {
            throw new FormValidationException("the form design can't be checked by the server", problems);
        }
        List<String> errors = new ArrayList<>();
        for (String key : new TreeSet<>(submitted.keySet())) {
            Field f = fields.get(key);
            if (f == null) errors.add("'" + key + "' is not a field on this form");
            else if (!f.editable()) errors.add("'" + key + "' is read-only on this form");
        }
        if (!errors.isEmpty()) throw new FormValidationException("form not valid", errors);

        Map<String, Object> values = new LinkedHashMap<>();
        for (Field f : fields.values()) {
            if (!f.editable()) continue;
            Object value = convert(f, submitted.get(f.key()), errors);
            if (isEmpty(f, value)) {
                if (f.required()) errors.add(f.label() + " is required");
                continue;
            }
            checkValue(f, value, errors);
            values.put(f.key(), value);
        }
        if (!errors.isEmpty()) throw new FormValidationException("form not valid", errors);

        // JSONLogic rules, with the same variables the browser gives them: data, row, input
        Map<String, Object> data = new LinkedHashMap<>(current);
        fields.values().stream().filter(Field::editable).forEach(f -> data.put(f.key(), values.get(f.key())));
        for (Field f : fields.values()) {
            if (!f.editable() || f.rule() == null) continue;
            Map<String, Object> context = new HashMap<>();
            context.put("data", data);
            context.put("row", data);
            context.put("input", data.get(f.key()));
            Object result = JsonLogic.apply(f.rule(), context);
            if (!Boolean.TRUE.equals(result)) {
                errors.add(f.label() + ": " + (result instanceof String s && !s.isBlank() ? s : "not valid"));
            }
        }
        if (!errors.isEmpty()) throw new FormValidationException("form not valid", errors);
        return values;
    }

    private static boolean isEmpty(Field f, Object value) {
        if (value == null || "".equals(value)) return true;
        return "checkbox".equals(f.type()) && Boolean.FALSE.equals(value) && f.required();   // required checkbox = must be ticked
    }

    private static Object convert(Field f, Object raw, List<String> errors) {
        if (raw == null) return null;
        switch (f.kind()) {
            case TEXT:
                if (raw instanceof String s) return s;
                break;
            case BOOLEAN:
                if (raw instanceof Boolean b) return b;
                if ("true".equals(raw)) return true;
                if ("false".equals(raw)) return false;
                if ("".equals(raw)) return null;
                break;
            case NUMBER:
            case INTEGER:
                try {
                    BigDecimal n = raw instanceof Number num ? new BigDecimal(num.toString())
                            : raw instanceof String s && !s.isBlank() ? new BigDecimal(s.trim()) : null;
                    if (n == null) { if ("".equals(raw)) return null; break; }
                    if (f.kind() == Kind.NUMBER) return n.doubleValue();
                    return n.longValueExact();
                } catch (NumberFormatException | ArithmeticException e) {
                    break;
                }
        }
        errors.add(f.label() + ": expected " + switch (f.kind()) {
            case TEXT -> "text";
            case BOOLEAN -> "true or false";
            case NUMBER -> "a number";
            case INTEGER -> "a whole number";
        });
        return null;
    }

    private static void checkValue(Field f, Object value, List<String> errors) {
        if (f.allowedValues() != null) {
            boolean ok = f.allowedValues().stream().anyMatch(allowed -> sameValue(allowed, value));
            if (!ok) errors.add(f.label() + ": not one of the choices");
        }
        if (value instanceof String s) {
            if (f.minLength() != null && s.length() < f.minLength()) errors.add(f.label() + ": at least " + f.minLength() + " characters");
            if (f.maxLength() != null && s.length() > f.maxLength()) errors.add(f.label() + ": at most " + f.maxLength() + " characters");
            if (f.pattern() != null && !f.pattern().matcher(s).matches()) errors.add(f.label() + ": wrong format");
        }
        if (value instanceof Number n) {
            if (f.min() != null && n.doubleValue() < f.min()) errors.add(f.label() + ": at least " + f.min());
            if (f.max() != null && n.doubleValue() > f.max()) errors.add(f.label() + ": at most " + f.max());
        }
    }

    private static boolean sameValue(String allowed, Object value) {
        if (value instanceof Number n) {
            try { return new BigDecimal(allowed).compareTo(new BigDecimal(n.toString())) == 0; }
            catch (NumberFormatException e) { return false; }
        }
        return allowed.equals(String.valueOf(value));
    }

    // ---------------------------------------------------------------- reading the design

    private void walk(JsonNode node) {
        if (node.isArray()) {
            node.forEach(this::walk);
            return;
        }
        if (!node.isObject()) return;

        String type = node.path("type").asText("");
        String key = node.path("key").asText("");
        String where = key.isEmpty() ? "A '" + type + "' component" : "Field '" + key + "'";

        // Logic the server can't run, on any component (a hidden panel hides its fields too)
        if (hasText(node.path("customConditional"))) problems.add(where + ": custom JavaScript conditions are not supported");
        JsonNode cond = node.path("conditional");
        if (hasText(cond.path("when")) || isNonEmptyObject(cond.path("json"))) {
            problems.add(where + ": conditional show/hide is not supported (the server would check fields the user can't see)");
        }
        if (hasText(node.path("calculateValue"))) problems.add(where + ": calculated values are not supported");

        boolean input = node.path("input").asBoolean(false) && !"button".equals(type);
        if (input) readField(node, type, key, where);

        for (String container : CONTAINERS) {
            if (node.has(container)) walk(node.get(container));
        }
    }

    private void readField(JsonNode c, String type, String key, String where) {
        if (key.isEmpty()) { problems.add("A '" + type + "' field has no Property Name"); return; }
        if (fields.containsKey(key)) { problems.add(where + " appears twice"); return; }
        if (c.path("multiple").asBoolean(false)) problems.add(where + ": multiple values are not supported");

        Kind kind;
        List<String> allowed = null;
        if (TEXT_TYPES.contains(type)) {
            kind = Kind.TEXT;
        } else if (NUMBER_TYPES.contains(type)) {
            kind = c.path("decimalLimit").isNumber() && c.path("decimalLimit").asInt() == 0 ? Kind.INTEGER : Kind.NUMBER;
        } else if ("checkbox".equals(type)) {
            kind = Kind.BOOLEAN;
        } else if (CHOICE_TYPES.contains(type)) {
            kind = switch (c.path("dataType").asText("")) {
                case "boolean" -> Kind.BOOLEAN;
                case "number" -> Kind.NUMBER;
                default -> Kind.TEXT;
            };
            JsonNode values = "radio".equals(type) ? c.path("values") : c.path("data").path("values");
            String dataSrc = c.path("dataSrc").asText("values");
            if ("select".equals(type) && !"values".equals(dataSrc)) {
                problems.add(where + ": choices must be listed in the form (Data Source Type: Values), not loaded from '" + dataSrc + "'");
            }
            allowed = new ArrayList<>();
            for (JsonNode v : values) allowed.add(v.path("value").asText());
        } else {
            problems.add(where + ": field type '" + type + "' is not supported by the server-side check");
            return;
        }

        JsonNode validate = c.path("validate");
        validate.fieldNames().forEachRemaining(name -> {
            if (CHECKED_SETTINGS.contains(name) || IGNORED_SETTINGS.contains(name)) return;
            if ("custom".equals(name)) {
                if (hasText(validate.get(name))) {
                    problems.add(where + ": custom JavaScript validation can't run on the server; use a JSONLogic rule instead");
                }
                return;
            }
            if (isSet(validate.get(name))) problems.add(where + ": validation setting '" + name + "' is not supported");
        });

        Pattern pattern = null;
        if (hasText(validate.path("pattern"))) {
            try {
                pattern = Pattern.compile(validate.get("pattern").asText());
            } catch (PatternSyntaxException e) {
                problems.add(where + ": the pattern is not a valid regular expression");
            }
        }

        JsonNode rule = readRule(validate.path("json"), where);

        String label = c.path("label").asText("");
        fields.put(key, new Field(key, label.isBlank() ? key : label, type, kind,
                !c.path("disabled").asBoolean(false), validate.path("required").asBoolean(false), allowed,
                intOrNull(validate.path("minLength")), intOrNull(validate.path("maxLength")),
                doubleOrNull(validate.path("min")), doubleOrNull(validate.path("max")), pattern, rule));
    }

    /** validate.json: an object, or the same as JSON text; "" = no rule */
    private JsonNode readRule(JsonNode json, String where) {
        JsonNode rule = json;
        if (json.isTextual()) {
            if (json.asText().isBlank()) return null;
            try {
                rule = MAPPER.readTree(json.asText());
            } catch (JsonProcessingException e) {
                problems.add(where + ": the JSONLogic rule is not valid JSON");
                return null;
            }
        }
        if (rule.isMissingNode() || rule.isNull() || (rule.isObject() && rule.isEmpty())) return null;
        Set<String> unsupported = JsonLogic.unsupportedOperators(rule);
        if (!unsupported.isEmpty()) {
            problems.add(where + ": JSONLogic operators not supported by the server: " + unsupported
                    + " (supported: " + new TreeSet<>(JsonLogic.OPERATORS) + ")");
            return null;
        }
        return rule;
    }

    private static boolean hasText(JsonNode n) {
        return n.isTextual() && !n.asText().isBlank();
    }

    private static boolean isNonEmptyObject(JsonNode n) {
        return (n.isObject() && !n.isEmpty()) || hasText(n);
    }

    /** true, a non-blank string, a number, or a non-empty object/array */
    private static boolean isSet(JsonNode n) {
        if (n == null || n.isNull() || n.isMissingNode()) return false;
        if (n.isBoolean()) return n.asBoolean();
        if (n.isTextual()) return !n.asText().isBlank();
        if (n.isContainerNode()) return !n.isEmpty();
        return true;
    }

    private static Integer intOrNull(JsonNode n) {
        Double d = doubleOrNull(n);
        return d == null ? null : d.intValue();
    }

    private static Double doubleOrNull(JsonNode n) {
        if (n.isNumber()) return n.doubleValue();
        if (hasText(n)) {
            try { return Double.parseDouble(n.asText().trim()); } catch (NumberFormatException e) { return null; }
        }
        return null;
    }
}
