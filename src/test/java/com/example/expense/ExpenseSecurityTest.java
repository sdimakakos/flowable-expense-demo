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

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Logs in as the users seeded by V2__seed_demo_users.sql (password "demo"),
 * so this also checks the app_user / app_role tables and the password hashes.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ExpenseSecurityTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void anonymousRequestsAreRejected() throws Exception {
        mvc.perform(get("/expenses")).andExpect(unauthenticated());
    }

    @Test
    void wrongPasswordIsRejected() throws Exception {
        mvc.perform(get("/me").with(httpBasic("anna", "wrong"))).andExpect(status().isUnauthorized());
    }

    @Test
    void rolesComeFromTheDatabase() throws Exception {
        assertEquals("[\"EMPLOYEE\"]", body(get("/me").with(httpBasic("anna", "demo"))).get("roles").toString());
        assertEquals("[\"EMPLOYEE\",\"MANAGER\"]", body(get("/me").with(httpBasic("maria", "demo"))).get("roles").toString());
    }

    @Test
    void employeeCannotSeeOrCompleteManagerTasks() throws Exception {
        mvc.perform(get("/tasks").with(httpBasic("anna", "demo"))).andExpect(status().isForbidden());
        mvc.perform(post("/tasks/any/complete").with(httpBasic("anna", "demo"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"approved\":true}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void employeeIsTakenFromTheLoginAndOnlySeesOwnExpenses() throws Exception {
        long id = submit("nikos", 40, "MEALS", "Lunch").get("id").asLong();

        assertEquals("nikos", body(get("/expenses/" + id).with(httpBasic("nikos", "demo"))).get("employee").asText());

        // anna can't see nikos's expense, maria (manager) can
        mvc.perform(get("/expenses/" + id).with(httpBasic("anna", "demo"))).andExpect(status().isNotFound());
        for (JsonNode e : body(get("/expenses").with(httpBasic("anna", "demo")))) {
            assertEquals("anna", e.get("employee").asText());
        }
        assertEquals("nikos", body(get("/expenses/" + id).with(httpBasic("maria", "demo"))).get("employee").asText());
    }

    @Test
    void managerApprovesAndIsRecordedAsDecider() throws Exception {
        JsonNode submitted = submit("anna", 500, "ACCOMMODATION", "Hotel");
        long id = submitted.get("id").asLong();
        assertEquals("SUBMITTED", submitted.get("status").asText());

        String taskId = null;
        for (JsonNode t : body(get("/tasks").with(httpBasic("maria", "demo")))) {
            if (t.at("/expense/id").asLong() == id) taskId = t.get("taskId").asText();
        }
        assertNotNull(taskId, "manager should see the new task, with its expense");

        JsonNode done = body(post("/tasks/" + taskId + "/complete").with(httpBasic("maria", "demo"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"approved\":true}"));
        assertEquals("maria", done.get("by").asText());

        JsonNode expense = body(get("/expenses/" + id).with(httpBasic("anna", "demo")));
        assertEquals("APPROVED", expense.get("status").asText());
        assertEquals("maria", expense.get("decidedBy").asText());
    }

    private JsonNode submit(String user, double amount, String type, String description) throws Exception {
        return body(post("/expenses").with(httpBasic(user, "demo"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":" + amount + ",\"expenseType\":\"" + type + "\",\"description\":\"" + description + "\"}"));
    }

    private JsonNode body(RequestBuilder request) throws Exception {
        String content = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(content);
    }
}
