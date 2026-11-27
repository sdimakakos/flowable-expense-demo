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
    void builtInReviewFormMatchesTheBpmn() throws Exception {
        JsonNode form = body(get("/forms/expense-review").with(httpBasic("anna", "demo")), status().isOk());
        assertEquals(0, form.get("version").asInt(), "no saved version yet: built-in default");
        assertTrue(form.at("/schema/components").isArray());

        assertEquals(List.of(), forms.check("expense-review", form.get("schema")),
                "the shipped form should have no warnings");
    }

    @Test
    void contractComesFromTheBpmnFormProperties() throws Exception {
        JsonNode contract = body(get("/forms/expense-review/contract").with(httpBasic("maria", "demo")), status().isOk());
        StringBuilder ids = new StringBuilder();
        contract.forEach(f -> ids.append(ids.isEmpty() ? "" : ",").append(f.get("id").asText()));
        assertEquals("employee,expenseType,amount,approved,comment", ids.toString());

        JsonNode approved = contract.get(3);
        assertTrue(approved.get("writable").asBoolean());
        assertTrue(approved.get("required").asBoolean());
        assertEquals("boolean", approved.get("type").asText());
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
    void savingWarnsAboutMismatchesWithTheBpmn() {
        // "approved" (required) missing, "amount" editable although read-only, "foo" not in the BPMN
        JsonNode schema = read("""
                {"components":[
                  {"type":"panel","key":"p","input":false,"components":[
                    {"type":"number","key":"amount","input":true},
                    {"type":"textfield","key":"foo","input":true}]},
                  {"type":"button","key":"submit","input":true}]}""");

        List<String> warnings = forms.check("expense-review", schema);
        assertEquals(3, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).contains("'approved'"));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("'amount'") && w.contains("read-only")));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("'foo'")));

        assertTrue(forms.check("not-in-bpmn", schema).get(0).contains("No start event or user task"));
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
