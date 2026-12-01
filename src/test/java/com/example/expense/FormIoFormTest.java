package com.example.expense;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The server-side reading of Form.io designs (FormIoForm) and its JSONLogic rules (JsonLogic). No Spring needed. */
class FormIoFormTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String FORM = """
            {"components":[
              {"type":"columns","input":false,"columns":[
                {"components":[{"type":"textfield","key":"employee","label":"Employee","input":true,"disabled":true}]},
                {"components":[{"type":"number","key":"days","label":"Days","input":true,"decimalLimit":0,
                                "validate":{"required":true,"min":1,"max":30}}]}]},
              {"type":"select","key":"reason","label":"Reason","input":true,"dataSrc":"values",
               "data":{"values":[{"label":"Late","value":"LATE"},{"label":"Wrong","value":"WRONG"}]}},
              {"type":"checkbox","key":"agree","label":"I agree","input":true,"validate":{"required":true}},
              {"type":"textfield","key":"code","label":"Code","input":true,
               "validate":{"pattern":"[A-Z]{3}","minLength":"","maxLength":"","custom":"","json":""},
               "conditional":{"show":null,"when":null,"eq":""}},
              {"type":"button","key":"submit","input":true}]}""";

    @Test
    void readsFieldsFromNestedLayoutAndIgnoresButtons() {
        FormIoForm form = FormIoForm.parse(read(FORM));
        assertEquals(List.of(), form.problems());
        assertEquals(List.of("employee", "days", "reason", "agree", "code"), List.copyOf(form.fields().keySet()));
        assertEquals(List.of("days", "reason", "agree", "code"), form.editableKeys());
        assertEquals(FormIoForm.Kind.INTEGER, form.fields().get("days").kind());
    }

    @Test
    void convertsAndChecksValues() {
        FormIoForm form = FormIoForm.parse(read(FORM));
        Map<String, Object> ok = form.validate(Map.of("days", "3", "reason", "LATE", "agree", true, "code", "ABC"), Map.of());
        assertEquals(Map.of("days", 3L, "reason", "LATE", "agree", true, "code", "ABC"), ok);

        assertErrors(form, Map.of("reason", "LATE", "agree", true), "Days is required");
        assertErrors(form, Map.of("days", 3, "agree", false), "I agree is required");            // required checkbox = ticked
        assertErrors(form, Map.of("days", 31, "agree", true), "Days: at most 30.0");
        assertErrors(form, Map.of("days", 2.5, "agree", true), "Days: expected a whole number");
        assertErrors(form, Map.of("days", 3, "agree", true, "reason", "OTHER"), "Reason: not one of the choices");
        assertErrors(form, Map.of("days", 3, "agree", true, "code", "abc"), "Code: wrong format");
        assertErrors(form, Map.of("days", 3, "agree", true, "employee", "x"), "'employee' is read-only on this form");
        assertErrors(form, Map.of("days", 3, "agree", true, "other", "x"), "'other' is not a field on this form");
    }

    @Test
    void jsonLogicRulesSeeSubmittedAndCurrentValues() {
        FormIoForm form = FormIoForm.parse(read("""
                {"components":[
                  {"type":"number","key":"amount","label":"Amount","input":true,"disabled":true},
                  {"type":"textarea","key":"reason","label":"Reason","input":true,"validate":{"json":
                    {"if":[{"or":[{"<=":[{"var":"data.amount"},1000]},{"var":"input"}]},true,"Explain amounts over 1000"]}}}]}"""));

        assertEquals(Map.of(), form.validate(Map.of(), Map.of("amount", 500.0)));
        assertErrors(form, Map.of(), Map.of("amount", 1500.0), "Reason: Explain amounts over 1000");
        assertEquals(Map.of("reason", "Board approved"), form.validate(Map.of("reason", "Board approved"), Map.of("amount", 1500.0)));
    }

    @Test
    void featuresTheServerCantCheckAreReported() {
        FormIoForm form = FormIoForm.parse(read("""
                {"components":[
                  {"type":"textfield","key":"a","input":true,"validate":{"custom":"valid = true"}},
                  {"type":"textfield","key":"b","input":true,"conditional":{"show":true,"when":"a","eq":"x"}},
                  {"type":"textfield","key":"c","input":true,"calculateValue":"value = 1"},
                  {"type":"textfield","key":"d","input":true,"multiple":true},
                  {"type":"file","key":"e","input":true},
                  {"type":"select","key":"f","input":true,"dataSrc":"url"},
                  {"type":"textfield","key":"g","input":true,"validate":{"json":{"cat":["a","b"]}}},
                  {"type":"textfield","key":"h","input":true,"validate":{"minWords":3}},
                  {"type":"textfield","key":"a","input":true}]}"""));

        List<String> p = form.problems();
        assertEquals(9, p.size(), p.toString());
        assertThrows(FormValidationException.class, () -> form.validate(Map.of(), Map.of()), "never checks half a design");
    }

    @Test
    void jsonLogicOperators() {
        Map<String, Object> data = Map.of("a", 1.0, "s", "yes", "f", false, "list", List.of("x", "y"));
        assertEquals(true, logic("{\"==\":[{\"var\":\"a\"},\"1\"]}", data));     // loose: "1" == 1
        assertEquals(false, logic("{\"===\":[{\"var\":\"a\"},\"1\"]}", data));    // strict
        assertEquals(true, logic("{\"!==\":[{\"var\":\"missing\"},false]}", data));
        assertEquals(true, logic("{\"!\":{\"var\":\"f\"}}", data));
        assertEquals("yes", logic("{\"or\":[{\"var\":\"f\"},{\"var\":\"s\"}]}", data));
        assertEquals(false, logic("{\"and\":[true,{\"var\":\"f\"},\"never\"]}", data));
        assertEquals(true, logic("{\"<\":[0,{\"var\":\"a\"},2]}", data));
        assertEquals(true, logic("{\"in\":[\"y\",{\"var\":\"list\"}]}", data));
        assertEquals("b", logic("{\"if\":[false,\"a\",{\"var\":\"f\"},\"x\",\"b\"]}", data));
        assertEquals("dflt", logic("{\"var\":[\"nope\",\"dflt\"]}", data));
        assertFalse(JsonLogic.truthy(""));
        assertFalse(JsonLogic.truthy(List.of()));
        assertTrue(JsonLogic.truthy("0"));
    }

    // --- helpers ---

    private static void assertErrors(FormIoForm form, Map<String, ?> submitted, String expected) {
        assertErrors(form, submitted, Map.of(), expected);
    }

    private static void assertErrors(FormIoForm form, Map<String, ?> submitted, Map<String, ?> current, String expected) {
        FormValidationException e = assertThrows(FormValidationException.class, () -> form.validate(submitted, current));
        assertTrue(e.errors().contains(expected), e.errors().toString());
    }

    private static Object logic(String rule, Object data) {
        return JsonLogic.apply(read(rule), data);
    }

    private static JsonNode read(String s) {
        try { return JSON.readTree(s); } catch (Exception e) { throw new IllegalArgumentException(e); }
    }
}
