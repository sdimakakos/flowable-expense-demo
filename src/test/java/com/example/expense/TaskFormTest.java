package com.example.expense;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.flowable.engine.HistoryService;
import org.flowable.engine.TaskService;
import org.flowable.task.api.Task;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.ResultMatcher;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The "Review expense" task form, described only by its Form.io design, through GET/POST /tasks/{id}/form. */
@SpringBootTest
@AutoConfigureMockMvc
class TaskFormTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TaskService taskService;
    @Autowired HistoryService historyService;
    @Autowired JdbcClient jdbc;

    @Test
    void formHasTheDesignTheCurrentValuesAndTheEditableKeys() throws Exception {
        long id = submitExpense("nikos", 850);
        JsonNode form = body(get("/tasks/" + taskFor(id) + "/form").with(httpBasic("maria", "demo")), status().isOk());

        assertEquals("expense-review", form.get("formKey").asText());
        assertEquals(0, form.get("formVersion").asInt(), "no saved design: the built-in one");
        assertEquals("Review expense", form.at("/schema/title").asText());
        assertEquals("nikos", form.at("/data/employee").asText());
        assertEquals("ACCOMMODATION", form.at("/data/expenseType").asText());
        assertEquals(850.0, form.at("/data/amount").asDouble());
        assertEquals("[\"approved\",\"comment\"]", form.get("editable").toString());
    }

    @Test
    void submittingTheFormCompletesTheTaskWithTypedValues() throws Exception {
        long id = submitExpense("nikos", 850);

        perform(submit(taskFor(id), "{\"approved\":false,\"comment\":\"Over the hotel limit\"}"), status().isOk());

        JsonNode expense = body(get("/expenses/" + id).with(httpBasic("nikos", "demo")), status().isOk());
        assertEquals("REJECTED", expense.get("status").asText());
        assertEquals("maria", expense.get("decidedBy").asText());

        String processId = expense.get("processInstanceId").asText();
        assertEquals(Boolean.FALSE, historicVariable(processId, "approved"), "a Boolean, as the gateway needs");
        assertEquals("Over the hotel limit", historicVariable(processId, "comment"));
    }

    @Test
    void stringValuesAreConvertedByTheFieldType() throws Exception {
        long id = submitExpense("anna", 300);
        perform(submit(taskFor(id), "{\"approved\":\"true\"}"), status().isOk());

        JsonNode expense = body(get("/expenses/" + id).with(httpBasic("anna", "demo")), status().isOk());
        assertEquals("APPROVED", expense.get("status").asText());
        assertEquals(Boolean.TRUE, historicVariable(expense.get("processInstanceId").asText(), "approved"));
    }

    /** The JSONLogic rule in the design runs on the server too, not only in the browser. */
    @Test
    void rejectingWithoutACommentIsRefusedByTheServer() throws Exception {
        String taskId = taskFor(submitExpense("anna", 300));

        JsonNode error = body(submit(taskId, "{\"approved\":false}"), status().isBadRequest());
        assertTrue(error.get("errors").get(0).asText().contains("Please give a reason for rejecting"), error.toString());
        assertNotNull(taskService.createTaskQuery().taskId(taskId).singleResult(), "task stays open");

        // The quick-decision endpoint goes through the same design
        perform(post("/tasks/" + taskId + "/complete").with(httpBasic("maria", "demo"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"approved\":false}"), status().isBadRequest());
    }

    @Test
    void missingRequiredFieldIsRejectedAndNothingChanges() throws Exception {
        String taskId = taskFor(submitExpense("anna", 300));

        JsonNode error = body(submit(taskId, "{\"comment\":\"forgot to decide\"}"), status().isBadRequest());
        assertTrue(error.get("errors").get(0).asText().contains("Decision is required"), error.toString());

        Task task = taskService.createTaskQuery().taskId(taskId).singleResult();
        assertNotNull(task, "task stays open");
        assertNull(task.getAssignee(), "nothing was changed");
    }

    @Test
    void readOnlyUnknownServerOwnedAndBadValuesAreRejected() throws Exception {
        String taskId = taskFor(submitExpense("anna", 300));

        for (String body : new String[] {
                "{\"approved\":true,\"amount\":5}",              // Disabled in the design
                "{\"approved\":true,\"sneaky\":\"x\"}",          // not in the design at all
                "{\"approved\":true,\"decidedBy\":\"nikos\"}",   // set by the server only
                "{\"approved\":\"maybe\"}",                      // not true / false
                "{\"approved\":true,\"comment\":" + json.writeValueAsString("x".repeat(1001)) + "}"}) {  // maxLength
            perform(submit(taskId, body), status().isBadRequest());
        }
        assertNotNull(taskService.createTaskQuery().taskId(taskId).singleResult(), "task stays open");
    }

    /** A task keeps the design version that was current when it was created. */
    @Test
    void waitingTasksKeepTheirDesignVersion() throws Exception {
        String oldTask = taskFor(submitExpense("anna", 300));
        try {
            // Save a design where the comment is always required
            ObjectNode schema = (ObjectNode) body(get("/forms/expense-review?version=0").with(httpBasic("maria", "demo")),
                    status().isOk()).get("schema");
            for (JsonNode c : schema.get("components")) {
                if ("comment".equals(c.path("key").asText())) ((ObjectNode) c.get("validate")).put("required", true);
            }
            int saved = body(put("/forms/expense-review").with(httpBasic("maria", "demo"))
                    .contentType(MediaType.APPLICATION_JSON).content(schema.toString()), status().isOk()).get("version").asInt();

            String newTask = taskFor(submitExpense("anna", 300));
            assertEquals(saved, body(get("/tasks/" + newTask + "/form").with(httpBasic("maria", "demo")), status().isOk())
                    .get("formVersion").asInt());
            perform(submit(newTask, "{\"approved\":true}"), status().isBadRequest());   // new design: comment required

            assertEquals(0, body(get("/tasks/" + oldTask + "/form").with(httpBasic("maria", "demo")), status().isOk())
                    .get("formVersion").asInt());
            perform(submit(oldTask, "{\"approved\":true}"), status().isOk());          // old design: comment optional
        } finally {
            // Other tests expect the built-in design
            jdbc.sql("delete from form_definition where form_key = 'expense-review'").update();
        }
    }

    @Test
    void employeesCannotUseTaskForms() throws Exception {
        String taskId = taskFor(submitExpense("anna", 300));
        perform(get("/tasks/" + taskId + "/form").with(httpBasic("anna", "demo")), status().isForbidden());
        perform(post("/tasks/" + taskId + "/form").with(httpBasic("anna", "demo"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"approved\":true}"), status().isForbidden());
    }

    @Test
    void unknownTaskIsNotFound() throws Exception {
        perform(get("/tasks/no-such-task/form").with(httpBasic("maria", "demo")), status().isNotFound());
    }

    // --- helpers ---

    private RequestBuilder submit(String taskId, String body) {
        return post("/tasks/" + taskId + "/form").with(httpBasic("maria", "demo"))
                .contentType(MediaType.APPLICATION_JSON).content(body);
    }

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

    private void perform(RequestBuilder request, ResultMatcher expected) throws Exception {
        mvc.perform(request).andExpect(expected);
    }

    private JsonNode body(RequestBuilder request, ResultMatcher expected) throws Exception {
        return json.readTree(mvc.perform(request).andExpect(expected).andReturn().getResponse().getContentAsString());
    }
}
