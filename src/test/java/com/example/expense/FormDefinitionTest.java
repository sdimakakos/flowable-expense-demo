package com.example.expense;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.ResultMatcher;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Form.io designs: storage and versions (form_definition table), access, and the check against the BPMN. */
@SpringBootTest
@AutoConfigureMockMvc
class FormDefinitionTest {

    private static final String MINIMAL_FORM = "{\"display\":\"form\",\"components\":[]}";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired FormDefinitionService forms;

    @Test
    void builtInReviewFormPassesTheChecks() throws Exception {
        JsonNode form = body(get("/forms/expense-review").with(httpBasic("anna", "demo")), status().isOk());
        assertEquals(0, form.get("version").asInt(), "no saved version yet: built-in default");
        assertTrue(form.at("/schema/components").isArray());

        FormDefinitionService.CheckResult check = forms.check("expense-review", form.get("schema"));
        assertEquals(List.of(), check.errors());
        assertEquals(List.of(), check.warnings());
    }

    /** The only thing taken from the BPMN: the variables its gateway reads right after the task. */
    @Test
    void requirementsComeFromTheGatewayAfterTheTask() throws Exception {
        JsonNode req = body(get("/forms/expense-review/requirements").with(httpBasic("maria", "demo")), status().isOk());
        assertTrue(req.get("usedInBpmn").asBoolean());
        assertEquals("[\"approved\"]", req.get("processReads").toString());
        assertTrue(req.get("serverOwned").toString().contains("\"amount\""));

        assertFalse(body(get("/forms/not-in-bpmn/requirements").with(httpBasic("maria", "demo")), status().isOk())
                .get("usedInBpmn").asBoolean());
    }

    @Test
    void variablesAreFoundInConditionExpressions() {
        java.util.Set<String> vars = new java.util.TreeSet<>();
        FormDefinitionService.addVariables("${approved && amount > limit.max && bean.check(x) || 'text' == status}", vars);
        assertEquals(java.util.Set.of("amount", "approved", "status", "x"), vars);
    }

    @Test
    void managerSavesNewVersionsAndOldOnesStay() throws Exception {
        String key = "test-" + UUID.randomUUID().toString().substring(0, 8);

        int v1 = body(save(key, "maria", MINIMAL_FORM), status().isOk()).get("version").asInt();
        String v2Schema = "{\"display\":\"form\",\"title\":\"second\",\"components\":[]}";
        int v2 = body(save(key, "maria", v2Schema), status().isOk()).get("version").asInt();
        assertEquals(1, v1);
        assertEquals(2, v2);

        JsonNode latest = body(get("/forms/" + key).with(httpBasic("anna", "demo")), status().isOk());
        assertEquals(2, latest.get("version").asInt());
        assertEquals("second", latest.at("/schema/title").asText());

        JsonNode first = body(get("/forms/" + key + "?version=1").with(httpBasic("anna", "demo")), status().isOk());
        assertTrue(first.at("/schema/title").isMissingNode());
    }

    @Test
    void designsTheServerCantEnforceAreRefused() throws Exception {
        // "approved" missing (the gateway reads it), "amount" editable (server-owned), custom JavaScript on "foo"
        String schema = """
                {"components":[
                  {"type":"panel","key":"p","input":false,"components":[
                    {"type":"number","key":"amount","input":true},
                    {"type":"textfield","key":"foo","input":true,"validate":{"custom":"valid = input.length > 2"}}]},
                  {"type":"button","key":"submit","input":true}]}""";

        List<String> errors = forms.check("expense-review", read(schema)).errors();
        assertEquals(3, errors.size(), errors.toString());
        assertTrue(errors.stream().anyMatch(e -> e.contains("'approved'") && e.contains("gateway")));
        assertTrue(errors.stream().anyMatch(e -> e.contains("'amount'") && e.contains("Disabled")));
        assertTrue(errors.stream().anyMatch(e -> e.contains("'foo'") && e.contains("JavaScript")));

        JsonNode refused = body(save("expense-review", "maria", schema), status().isBadRequest());
        assertEquals(3, refused.get("errors").size());
        assertEquals(0, body(get("/forms/expense-review").with(httpBasic("maria", "demo")), status().isOk())
                .get("version").asInt(), "nothing was saved");
    }

    @Test
    void aKeyNoTaskUsesIsSavedWithAWarning() throws Exception {
        String key = "test-" + UUID.randomUUID().toString().substring(0, 8);
        JsonNode saved = body(save(key, "maria", MINIMAL_FORM), status().isOk());
        assertTrue(saved.get("warnings").get(0).asText().contains("No user task or start event"));
    }

    @Test
    void onlyManagersCanSave() throws Exception {
        perform(save("expense-review", "anna", MINIMAL_FORM), status().isForbidden());
    }

    @Test
    void badKeysAndNonFormioBodiesAreRejected() throws Exception {
        perform(save("Bad_Key", "maria", MINIMAL_FORM), status().isBadRequest());
        perform(save("ok-key", "maria", "{\"foo\":1}"), status().isBadRequest());
    }

    @Test
    void unknownFormIsNotFound() throws Exception {
        perform(get("/forms/no-such-form").with(httpBasic("maria", "demo")), status().isNotFound());
    }

    // --- helpers ---

    private RequestBuilder save(String key, String user, String schema) {
        return put("/forms/" + key).with(httpBasic(user, "demo"))
                .contentType(MediaType.APPLICATION_JSON).content(schema);
    }

    private JsonNode read(String s) {
        try { return json.readTree(s); } catch (Exception e) { throw new IllegalArgumentException(e); }
    }

    private void perform(RequestBuilder request, ResultMatcher expected) throws Exception {
        mvc.perform(request).andExpect(expected);
    }

    private JsonNode body(RequestBuilder request, ResultMatcher expected) throws Exception {
        return json.readTree(mvc.perform(request).andExpect(expected).andReturn().getResponse().getContentAsString());
    }
}
