package com.example.expense;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.runtime.ProcessInstance;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.ResultMatcher;

import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The process modeller's server side: reading models, the validator's rules, drafts and publishing.
 * Publishing tests use their own process keys, so the expenseApproval process the other tests use is never changed.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ProcessModelTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired RuntimeService runtimeService;
    @Autowired RepositoryService repositoryService;

    // ---------------------------------------------------------------- reading

    @Test
    void onlyManagersReachTheModeller() throws Exception {
        mvc.perform(get("/models").with(httpBasic("nikos", "demo"))).andExpect(status().isForbidden());
        mvc.perform(get("/models/expenseApproval").with(httpBasic("anna", "demo"))).andExpect(status().isForbidden());
        mvc.perform(get("/process-modeller").with(httpBasic("nikos", "demo"))).andExpect(status().isForbidden());
        mvc.perform(get("/process-modeller").with(httpBasic("maria", "demo")))
                .andExpect(status().isOk()).andExpect(forwardedUrl("/index.html"));
        mvc.perform(get("/form-builder").with(httpBasic("anna", "demo"))).andExpect(status().isForbidden());
        mvc.perform(get("/form-builder").with(httpBasic("maria", "demo"))).andExpect(forwardedUrl("/index.html"));
        mvc.perform(get("/modeler.html").with(httpBasic("maria", "demo"))).andExpect(redirectedUrl("/process-modeller"));
    }

    @Test
    void paletteOffersCatalogueGroupsFormsAndVariables() throws Exception {
        JsonNode palette = body(get("/models/palette").with(httpBasic("maria", "demo")), status().isOk());
        assertEquals(3, palette.get("actions").size());
        assertEquals("[\"managers\"]", palette.get("groups").toString());
        assertTrue(palette.get("forms").toString().contains("\"expense-review\""));
        List<String> vars = new ArrayList<>();
        palette.get("variables").forEach(v -> vars.add(v.get("name").asText()));
        assertTrue(vars.containsAll(List.of("amount", "employee", "approved", "outcome", "comment")), vars.toString());
    }

    @Test
    void currentProcessOpensWithItsDiagramAndPassesTheChecks() throws Exception {
        JsonNode model = body(get("/models/expenseApproval").with(httpBasic("maria", "demo")), status().isOk());
        assertEquals("published", model.get("source").asText());
        assertTrue(model.get("publishedVersion").asInt() >= 1);
        assertTrue(model.get("xml").asText().contains("bpmndi:BPMNDiagram"), "bpmn-js needs the diagram");

        assertEquals(List.of(), problems("expenseApproval", originalXml()));
    }

    // ---------------------------------------------------------------- rules

    @Test
    void serviceTaskMustBeACatalogueAction() throws Exception {
        String xml = originalXml().replace("${expenseActions.autoApprove(execution)}", "${expenseActions.notify(execution, 'HACKED')}");
        assertProblem(problems("expenseApproval", xml), "autoApprove", "not one of the actions");

        String javaClass = originalXml().replace("flowable:expression=\"${expenseActions.autoApprove(execution)}\"",
                "flowable:class=\"com.example.Evil\"");
        assertProblem(problems("expenseApproval", javaClass), "autoApprove", "Java classes");
    }

    @Test
    void conditionsAllowNoMethodCallsAndNeedAVariableSource() throws Exception {
        assertProblem(problems("expenseApproval", originalXml().replace("${amount <= 100}", "${amount.intValue() <= 100}")),
                "f2", "method calls");
        assertProblem(problems("expenseApproval", originalXml().replace("${amount <= 100}", "${expenseActions.autoApprove(execution)}")),
                "f2", "method calls");
        assertProblem(problems("expenseApproval", originalXml().replace("${amount <= 100}", "${amount <= limit}")),
                "f2", "reads 'limit', but nothing sets it");
        assertProblem(problems("expenseApproval", originalXml().replace("${amount <= 100}", "${execution != null}")),
                "f2", "'execution' is not allowed");
    }

    @Test
    void userTaskNeedsAKnownGroupAndAnExistingForm() throws Exception {
        assertProblem(problems("expenseApproval", originalXml().replace("flowable:formKey=\"expense-review\"", "flowable:formKey=\"no-such-form\"")),
                "managerReview", "doesn't exist");
        assertProblem(problems("expenseApproval", originalXml().replace("flowable:candidateGroups=\"managers\"", "flowable:candidateGroups=\"admins\"")),
                "managerReview", "Unknown group 'admins'");
        assertProblem(problems("expenseApproval", originalXml().replace("flowable:candidateGroups=\"managers\"",
                "flowable:candidateGroups=\"managers\" flowable:assignee=\"maria\"")), "managerReview", "not to a person");
    }

    @Test
    void decisionAfterATaskNeedsARequiredFormField() throws Exception {
        // the gateway after the review would read 'urgent', which the expense-review form doesn't have
        String xml = originalXml().replace("${approved}]]>", "${approved && urgent}]]>");
        List<ProcessModelValidator.Problem> problems = problems("expenseApproval", xml);
        assertProblem(problems, "managerReview", "form 'expense-review' has no such field");
    }

    @Test
    void unsupportedElementsAndWrongKeyAreRefused() throws Exception {
        String script = originalXml().replaceFirst("<serviceTask id=\"autoApprove\"[^>]*/>",
                "<scriptTask id=\"autoApprove\" name=\"Auto-approve\" scriptFormat=\"groovy\"><script>1</script></scriptTask>");
        assertProblem(problems("expenseApproval", script), "autoApprove", "not supported by the modeller");

        assertProblem(problems("otherKey", originalXml()), "expenseApproval", "must be 'otherKey'");

        // without its default flow, the "Approved?" gateway has a flow that nothing decides, and nothing catches the rest
        List<ProcessModelValidator.Problem> noDefault = problems("expenseApproval", originalXml().replace(" default=\"f7\"", ""));
        assertProblem(noDefault, "decision", "needs a default flow");
        assertProblem(noDefault, "f7", "without a condition");
    }

    @Test
    void everyStepIsConnected() throws Exception {
        // a task dropped on the canvas but never connected
        String loose = originalXml().replace("<endEvent id=\"endRejected\" name=\"Rejected\"/>",
                "<endEvent id=\"endRejected\" name=\"Rejected\"/>\n<serviceTask id=\"loose\" name=\"Loose\" flowable:expression=\"${expenseActions.autoApprove(execution)}\"/>");
        List<ProcessModelValidator.Problem> problems = problems("expenseApproval", loose);
        assertProblem(problems, "loose", "no incoming flow");
        assertProblem(problems, "loose", "no outgoing flow");
    }

    @Test
    void doctypeIsRefusedBeforeParsing() throws Exception {
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>" + originalXml().substring(originalXml().indexOf("<definitions"));
        JsonNode res = body(put("/models/xxeTest").with(httpBasic("maria", "demo"))
                .contentType(MediaType.APPLICATION_XML).content(xxe), status().isBadRequest());
        assertTrue(res.get("problems").toString().contains("DOCTYPE"), res.toString());
    }

    @Test
    void conditionGrammar() {
        Set<String> vars = new TreeSet<>();
        assertNull(ProcessModelValidator.parseCondition("${amount > 100 && expenseType == 'TRAVEL' || !approved}", vars));
        assertEquals(Set.of("amount", "expenseType", "approved"), vars);
        assertNull(ProcessModelValidator.parseCondition("${(amount ge 10) and not approved}", new TreeSet<>()));
        assertNotNull(ProcessModelValidator.parseCondition("${a} ${b}", new TreeSet<>()));
        assertNotNull(ProcessModelValidator.parseCondition("amount > 100", new TreeSet<>()));
        assertNotNull(ProcessModelValidator.parseCondition("${x[0]}", new TreeSet<>()));
        assertNotNull(ProcessModelValidator.parseCondition("${a = 1}", new TreeSet<>()));
        assertNotNull(ProcessModelValidator.parseCondition("${T(java.lang.Runtime)}", new TreeSet<>()));
    }

    // ---------------------------------------------------------------- drafts and publishing

    @Test
    void draftIsSavedThenPublishedAsANewVersion() throws Exception {
        String key = "modelTest" + UUID.randomUUID().toString().substring(0, 8);
        String xml = xmlFor(key);

        JsonNode saved = body(put("/models/" + key).with(httpBasic("maria", "demo"))
                .contentType(MediaType.APPLICATION_XML).content(xml.replace("managers", "admins")), status().isOk());
        assertEquals(1, saved.get("problems").size(), "an invalid draft is kept, with its problems");

        JsonNode draft = body(get("/models/" + key).with(httpBasic("maria", "demo")), status().isOk());
        assertEquals("draft", draft.get("source").asText());
        assertEquals("maria", draft.get("draftUpdatedBy").asText());
        assertEquals(0, draft.get("publishedVersion").asInt());

        JsonNode refused = body(post("/models/" + key + "/publish").with(httpBasic("maria", "demo"))
                .contentType(MediaType.APPLICATION_XML).content(xml.replace("managers", "admins")), status().isBadRequest());
        assertEquals("managerReview", refused.at("/problems/0/elementId").asText());

        JsonNode v1 = body(post("/models/" + key + "/publish").with(httpBasic("maria", "demo"))
                .contentType(MediaType.APPLICATION_XML).content(xml), status().isOk());
        assertEquals(1, v1.get("version").asInt());

        JsonNode published = body(get("/models/" + key).with(httpBasic("maria", "demo")), status().isOk());
        assertEquals("published", published.get("source").asText(), "publishing clears the draft");

        JsonNode pubs = body(get("/models/" + key + "/publications").with(httpBasic("maria", "demo")), status().isOk());
        assertEquals(1, pubs.size());
        assertEquals("maria", pubs.get(0).get("publishedBy").asText());

        JsonNode list = body(get("/models").with(httpBasic("maria", "demo")), status().isOk());
        assertTrue(list.toString().contains("\"key\":\"" + key + "\""));
    }

    @Test
    void runningInstanceStaysOnItsVersion() throws Exception {
        String key = "modelTest" + UUID.randomUUID().toString().substring(0, 8);
        List<String> started = new ArrayList<>();
        try {
            publish(key, xmlFor(key));
            ProcessInstance first = start(key);
            started.add(first.getId());

            publish(key, xmlFor(key).replace("name=\"Review expense\"", "name=\"Review expense (v2)\""));
            ProcessInstance second = start(key);
            started.add(second.getId());

            assertEquals(1, version(first), "started before v2: keeps v1");
            assertEquals(2, version(second), "started after: uses v2");
            assertEquals(2, body(get("/models/" + key + "/publications").with(httpBasic("maria", "demo")), status().isOk()).size());
        } finally {
            // leave no open "managers" task behind for the other tests
            started.forEach(id -> runtimeService.deleteProcessInstance(id, "test cleanup"));
        }
    }

    // ---------------------------------------------------------------- helpers

    private static String originalXml() throws Exception {
        return new String(new ClassPathResource("processes/expense-approval.bpmn20.xml").getInputStream().readAllBytes(),
                StandardCharsets.UTF_8);
    }

    /** The expense process under another key: a valid model the publishing tests can deploy freely. */
    private static String xmlFor(String key) throws Exception {
        return originalXml().replace("id=\"expenseApproval\"", "id=\"" + key + "\"")
                .replace("bpmnElement=\"expenseApproval\"", "bpmnElement=\"" + key + "\"");
    }

    private void publish(String key, String xml) throws Exception {
        body(post("/models/" + key + "/publish").with(httpBasic("maria", "demo"))
                .contentType(MediaType.APPLICATION_XML).content(xml), status().isOk());
    }

    private ProcessInstance start(String key) {
        return runtimeService.startProcessInstanceByKey(key,
                Map.of("expenseId", -1L, "employee", "nikos", "amount", 850.0, "expenseType", "TRAVEL"));
    }

    private int version(ProcessInstance pi) {
        return repositoryService.getProcessDefinition(pi.getProcessDefinitionId()).getVersion();
    }

    private List<ProcessModelValidator.Problem> problems(String key, String xml) throws Exception {
        JsonNode res = body(post("/models/" + key + "/validate").with(httpBasic("maria", "demo"))
                .contentType(MediaType.APPLICATION_XML).content(xml), status().isOk());
        List<ProcessModelValidator.Problem> out = new ArrayList<>();
        res.get("problems").forEach(p -> out.add(new ProcessModelValidator.Problem(
                p.get("elementId").isNull() ? null : p.get("elementId").asText(), p.get("message").asText())));
        return out;
    }

    private static void assertProblem(List<ProcessModelValidator.Problem> problems, String elementId, String text) {
        assertTrue(problems.stream().anyMatch(p -> Objects.equals(p.elementId(), elementId) && p.message().contains(text)),
                "expected a problem on " + elementId + " containing \"" + text + "\", got: " + problems);
    }

    private JsonNode body(RequestBuilder request, ResultMatcher expected) throws Exception {
        String content = mvc.perform(request).andExpect(expected).andReturn().getResponse().getContentAsString();
        return content.isEmpty() ? json.nullNode() : json.readTree(content);
    }
}
