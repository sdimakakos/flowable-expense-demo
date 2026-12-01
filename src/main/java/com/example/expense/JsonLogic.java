package com.example.expense;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.*;

/**
 * A small JSONLogic evaluator (https://jsonlogic.com), for the rules in Form.io designs (Validation tab → JSONLogic).
 * The browser runs the same rule with Form.io's own JSONLogic, so a rule is written once and checked on both sides.
 *
 * Supported operators: var, if / ?:, and, or, !, !!, ==, !=, ===, !==, <, <=, >, >=, in.
 * A design that uses any other operator is refused when it is saved (see unsupportedOperators),
 * so the server never silently skips part of a rule.
 */
final class JsonLogic {

    static final Set<String> OPERATORS = Set.of(
            "var", "if", "?:", "and", "or", "!", "!!", "==", "!=", "===", "!==", "<", "<=", ">", ">=", "in");

    private JsonLogic() {}

    /** Operators in the rule this evaluator doesn't know (empty = the rule can be checked on the server). */
    static Set<String> unsupportedOperators(JsonNode rule) {
        Set<String> out = new TreeSet<>();
        collectUnsupported(rule, out);
        return out;
    }

    private static void collectUnsupported(JsonNode node, Set<String> out) {
        if (node.isArray()) {
            node.forEach(n -> collectUnsupported(n, out));
        } else if (node.isObject()) {
            if (node.size() != 1) {
                out.add("(object with " + node.size() + " keys)");
                return;
            }
            String op = node.fieldNames().next();
            if (!OPERATORS.contains(op)) out.add(op);
            collectUnsupported(node.get(op), out);
        }
    }

    /** Evaluates the rule against data (Maps, Lists, Strings, Numbers, Booleans, null). */
    static Object apply(JsonNode rule, Object data) {
        if (rule == null || rule.isNull() || rule.isMissingNode()) return null;
        if (rule.isArray()) {
            List<Object> out = new ArrayList<>();
            rule.forEach(r -> out.add(apply(r, data)));
            return out;
        }
        if (!rule.isObject()) return literal(rule);
        if (rule.size() != 1) throw new IllegalArgumentException("JSONLogic: an operation has exactly one key");

        String op = rule.fieldNames().next();
        JsonNode argNode = rule.get(op);
        List<JsonNode> args = new ArrayList<>();
        if (argNode.isArray()) argNode.forEach(args::add); else args.add(argNode);

        switch (op) {
            case "var": {
                Object path = args.isEmpty() ? null : apply(args.get(0), data);
                Object value = lookup(data, path);
                return value == null && args.size() > 1 ? apply(args.get(1), data) : value;
            }
            case "if":
            case "?:": {
                // [cond1, then1, cond2, then2, ..., else]: only the chosen branch is evaluated
                int i = 0;
                for (; i + 1 < args.size(); i += 2) {
                    if (truthy(apply(args.get(i), data))) return apply(args.get(i + 1), data);
                }
                return i < args.size() ? apply(args.get(i), data) : null;
            }
            case "and": {
                Object last = null;
                for (JsonNode a : args) { last = apply(a, data); if (!truthy(last)) return last; }
                return last;
            }
            case "or": {
                Object last = null;
                for (JsonNode a : args) { last = apply(a, data); if (truthy(last)) return last; }
                return last;
            }
            case "!":  return !truthy(arg(args, 0, data));
            case "!!": return truthy(arg(args, 0, data));
            case "==":  return looseEquals(arg(args, 0, data), arg(args, 1, data));
            case "!=":  return !looseEquals(arg(args, 0, data), arg(args, 1, data));
            case "===": return strictEquals(arg(args, 0, data), arg(args, 1, data));
            case "!==": return !strictEquals(arg(args, 0, data), arg(args, 1, data));
            case "<":  return compareChain(args, data, false);
            case "<=": return compareChain(args, data, true);
            case ">":  return toNumber(arg(args, 0, data)) > toNumber(arg(args, 1, data));
            case ">=": return toNumber(arg(args, 0, data)) >= toNumber(arg(args, 1, data));
            case "in": {
                Object needle = arg(args, 0, data);
                Object haystack = arg(args, 1, data);
                if (haystack instanceof String s) return needle != null && s.contains(String.valueOf(needle));
                if (haystack instanceof List<?> list) return list.stream().anyMatch(x -> strictEquals(x, needle));
                return false;
            }
            default:
                throw new IllegalArgumentException("JSONLogic operator not supported: " + op);
        }
    }

    /** JSONLogic truthiness (as in JavaScript, except that an empty array is false). */
    static boolean truthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) { double d = n.doubleValue(); return d != 0 && !Double.isNaN(d); }
        if (v instanceof String s) return !s.isEmpty();
        if (v instanceof Collection<?> c) return !c.isEmpty();
        return true;
    }

    // ---------------------------------------------------------------- helpers

    private static Object arg(List<JsonNode> args, int i, Object data) {
        return i < args.size() ? apply(args.get(i), data) : null;
    }

    /** {"<": [a, b]} or the "between" form {"<": [a, b, c]} */
    private static boolean compareChain(List<JsonNode> args, Object data, boolean orEqual) {
        double a = toNumber(arg(args, 0, data));
        double b = toNumber(arg(args, 1, data));
        boolean ok = orEqual ? a <= b : a < b;
        if (args.size() > 2) {
            double c = toNumber(arg(args, 2, data));
            ok = ok && (orEqual ? b <= c : b < c);
        }
        return ok;
    }

    private static Object literal(JsonNode n) {
        if (n.isTextual()) return n.asText();
        if (n.isBoolean()) return n.asBoolean();
        if (n.isNumber()) return n.doubleValue();
        return null;
    }

    /** "data.comment" -> data["data"]["comment"]; "" or null -> the whole data */
    private static Object lookup(Object data, Object path) {
        if (path == null || "".equals(path)) return data;
        String p = path instanceof Number n ? String.valueOf(n.longValue()) : String.valueOf(path);
        Object current = data;
        for (String part : p.split("\\.")) {
            if (current instanceof Map<?, ?> m) {
                current = m.get(part);
            } else if (current instanceof List<?> list) {
                try { current = list.get(Integer.parseInt(part)); } catch (RuntimeException e) { return null; }
            } else {
                return null;
            }
        }
        return current;
    }

    private static boolean strictEquals(Object a, Object b) {
        if (a == null || b == null) return a == null && b == null;
        if (a instanceof Number x && b instanceof Number y) return x.doubleValue() == y.doubleValue();
        if (a instanceof String || a instanceof Boolean) return a.equals(b);
        return false;   // arrays and objects compare by identity in JavaScript
    }

    /** JavaScript ==, for the value types a form produces. */
    private static boolean looseEquals(Object a, Object b) {
        if (a == null || b == null) return a == null && b == null;
        if (a instanceof Boolean) return looseEquals(toNumber(a), b);
        if (b instanceof Boolean) return looseEquals(a, toNumber(b));
        if (a instanceof Number || b instanceof Number) {
            if (a instanceof Collection<?> || b instanceof Collection<?>) return false;
            return toNumber(a) == toNumber(b);
        }
        return strictEquals(a, b);
    }

    private static double toNumber(Object v) {
        if (v == null) return 0;
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof Boolean b) return b ? 1 : 0;
        if (v instanceof String s) {
            if (s.isBlank()) return 0;
            try { return Double.parseDouble(s.trim()); } catch (NumberFormatException e) { return Double.NaN; }
        }
        return Double.NaN;
    }
}
