package com.example.expense;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flowable.engine.FormService;
import org.flowable.engine.HistoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.task.api.Task;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.ResultMatcher;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The "Review expense" task form (form properties in the BPMN) through GET/POST /tasks/{id}/form. */
@SpringBootTest
@AutoConfigureMockMvc
class TaskFormTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TaskService taskService;
    @Autowired FormService formService;
    @Autowired RuntimeService runtimeService;
    @Autowired HistoryService historyService;

    @Test
    void formDescribesTheFieldsWithCurrentValues() throws Exception {
        long id = submitExpense("nikos", 850);
        JsonNode form = body(get("/tasks/" + taskFor(id) + "/form").with(httpBasic("maria", "demo")), status().isOk());

        assertEquals("expense-review", form.get("formKey").asText());
        JsonNode f = form.get("fields");
        assertEquals("employee,expenseType,amount,approved,comment", ids(f));

        assertEquals("nikos", f.get(0).get("value").asText());
        assertFalse(f.get(0).get("writable").asBoolean());
        assertEquals("double", f.get(2).get("type").asText());
        assertEquals(850.0, f.get(2).get("value").asDouble());
        assertEquals("boolean", f.get(3).get("type").asText());
        assertTrue(f.get(3).get("required").asBoolean());
        assertFalse(f.get(4).get("required").asBoolean());
    }

    @Test
    void submittingTheFormCompletesTheTask() throws Exception {
        long id = submitExpense("nikos", 850);
        String taskId = taskFor(id);

        body(post("/tasks/" + taskId + "/form").with(httpBasic("maria", "demo"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"approved\":\"false\",\"comment\":\"Over the hotel limit\"}"), status().isOk());

        JsonNode expense = body(get("/expenses/" + id).with(httpBasic("nikos", "demo")), status().isOk());
        assertEquals("REJECTED", expense.get("status").asText());
        assertEquals("maria", expense.get("decidedBy").asText());

        // The form's values are now ordinary process variables, converted by type
        String processId = expense.get("processInstanceId").asText();
        assertEquals(Boolean.FALSE, historicVariable(processId, "approved"));
        assertEquals("Over the hotel limit", historicVariable(processId, "comment"));
    }

    @Test
    void missingRequiredFieldIsRejectedAndNothingChanges() throws Exception {
        long id = submitExpense("anna", 300);
        String taskId = taskFor(id);

        perform(post("/tasks/" + taskId + "/form").with(httpBasic("maria", "demo"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"comment\":\"forgot to decide\"}"), status().isBadRequest());

        Task task = taskService.createTaskQuery().taskId(taskId).singleResult();
        assertNotNull(task, "task stays open");
        assertNull(task.getAssignee(), "assignee is rolled back with the failed submit");
    }

    @Test
    void readOnlyAndUnknownFieldsAreRejected() throws Exception {
        String taskId = taskFor(submitExpense("anna", 300));

        for (String body : new String[] {
                "{\"approved\":\"true\",\"amount\":\"5\"}",           // read-only on this form
                "{\"approved\":\"true\",\"decidedBy\":\"nikos\"}"}) {  // not on the form at all
            perform(post("/tasks/" + taskId + "/form").with(httpBasic("maria", "demo"))
                    .contentType(MediaType.APPLICATION_JSON).content(body), status().isBadRequest());
        }
        assertNotNull(taskService.createTaskQuery().taskId(taskId).singleResult(), "task stays open");
    }

    @Test
    void employeesCannotUseTaskForms() throws Exception {
        String taskId = taskFor(submitExpense("anna", 300));
        perform(get("/tasks/" + taskId + "/form").with(httpBasic("anna", "demo")), status().isForbidden());
        perform(post("/tasks/" + taskId + "/form").with(httpBasic("anna", "demo"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"approved\":\"true\"}"), status().isForbidden());
    }

    @Test
    void unknownTaskIsNotFound() throws Exception {
        perform(get("/tasks/no-such-task/form").with(httpBasic("maria", "demo")), status().isNotFound());
    }

    /** Why the controller filters the keys: the engine itself stores extra keys as process variables. */
    @Test
    void engineStoresExtraKeysAsVariables() {
        ProcessInstance pi = runtimeService.startProcessInstanceByKey("expenseApproval",
                Map.of("employee", "anna", "amount", 300.0));
        Task task = taskService.createTaskQuery().processInstanceId(pi.getId()).singleResult();

        formService.submitTaskFormData(task.getId(), Map.of("approved", "true", "sneaky", "value"));

        assertEquals("value", historicVariable(pi.getId(), "sneaky"));
    }

    // --- helpers ---

    private long submitExpense(String user, double amount) throws Exception {
        return body(post("/expenses").with(httpBasic(user, "demo"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":" + amount + ",\"expenseType\":\"ACCOMMODATION\",\"description\":\"Hotel\"}"),
                status().isOk()).get("id").asLong();
    }

    private String taskFor(long expenseId) throws Exception {
        for (JsonNode t : body(get("/tasks").with(httpBasic("maria", "demo")), status().isOk())) {
            if (t.at("/expense/id").asLong() == expenseId) return t.get("taskId").asText();
        }
        throw new AssertionError("no task for expense " + expenseId);
    }

    private Object historicVariable(String processInstanceId, String name) {
        return historyService.createHistoricVariableInstanceQuery()
                .processInstanceId(processInstanceId).variableName(name).singleResult().getValue();
    }

    private static String ids(JsonNode fields) {
        StringBuilder s = new StringBuilder();
        fields.forEach(f -> s.append(s.isEmpty() ? "" : ",").append(f.get("id").asText()));
        return s.toString();
    }

    private void perform(RequestBuilder request, ResultMatcher expected) throws Exception {
        mvc.perform(request).andExpect(expected);
    }

    private JsonNode body(RequestBuilder request, ResultMatcher expected) throws Exception {
        return json.readTree(mvc.perform(request).andExpect(expected).andReturn().getResponse().getContentAsString());
    }
}
