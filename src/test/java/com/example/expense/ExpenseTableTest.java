package com.example.expense;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flowable.engine.HistoryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The expense table (V3__create_expense_table.sql) and how it stays in step with the process. */
@SpringBootTest
@AutoConfigureMockMvc
class ExpenseTableTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired HistoryService historyService;

    @Test
    void expenseTypesEndpointListsTheEnumCodes() throws Exception {
        JsonNode codes = json.readTree(mvc.perform(get("/expense-types").with(httpBasic("anna", "demo")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(Arrays.stream(ExpenseType.values()).map(Enum::name).toList().toString(),
                codes.toString().replace("\"", "").replace(",", ", "));
    }

    @Test
    void smallExpenseIsStoredWithItsTypeAndAutoApproved() throws Exception {
        JsonNode e = submit("anna", "{\"amount\":40.50,\"expenseType\":\"MEALS\",\"description\":\"Lunch\"}");

        Map<String, Object> row = row(e.get("id").asLong());
        assertEquals("MEALS", row.get("expense_type"));
        assertEquals("APPROVED", row.get("status"));
        assertEquals(0, new java.math.BigDecimal("40.50").compareTo((java.math.BigDecimal) row.get("amount")));
        assertNull(row.get("decided_by"), "auto-approved: nobody decided");
        assertNotNull(row.get("decided_at"));

        // The process points back to the row, and the row points to the process
        String pi = (String) row.get("process_instance_id");
        assertNotNull(pi);
        Object expenseId = historyService.createHistoricVariableInstanceQuery()
                .processInstanceId(pi).variableName("expenseId").singleResult().getValue();
        assertEquals(e.get("id").asLong(), ((Number) expenseId).longValue());
    }

    @Test
    void rejectionIsRecordedOnTheRow() throws Exception {
        long id = submit("nikos", "{\"amount\":300,\"expenseType\":\"TRAVEL\",\"description\":\"Train\"}").get("id").asLong();
        assertEquals("SUBMITTED", row(id).get("status"));

        String taskId = null;
        for (JsonNode t : json.readTree(mvc.perform(get("/tasks").with(httpBasic("maria", "demo")))
                .andReturn().getResponse().getContentAsString())) {
            if (t.at("/expense/id").asLong() == id) taskId = t.get("taskId").asText();
        }
        assertNotNull(taskId);
        mvc.perform(post("/tasks/" + taskId + "/complete").with(httpBasic("maria", "demo"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"approved\":false,\"comment\":\"Book the train earlier\"}")).andExpect(status().isOk());

        Map<String, Object> row = row(id);
        assertEquals("REJECTED", row.get("status"));
        assertEquals("maria", row.get("decided_by"));
        assertNotNull(row.get("decided_at"));
    }

    @Test
    void unknownOrMissingTypeIsRejectedAndNothingIsStored() throws Exception {
        long before = count();
        mvc.perform(post("/expenses").with(httpBasic("anna", "demo")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":10,\"expenseType\":\"YACHT\",\"description\":\"x\"}"))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/expenses").with(httpBasic("anna", "demo")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":10,\"description\":\"x\"}"))
            .andExpect(status().isBadRequest());
        assertEquals(before, count());
    }

    @Test
    void databaseItselfRejectsUnknownTypeCodes() {
        // The CHECK constraint guards the column even against code that bypasses the enum
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.sql("""
                insert into expense (employee, expense_type, amount, status)
                values ('anna', 'YACHT', 1, 'SUBMITTED')""").update());
    }

    private JsonNode submit(String user, String body) throws Exception {
        return json.readTree(mvc.perform(post("/expenses").with(httpBasic(user, "demo"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private Map<String, Object> row(long id) {
        // Lower-case keys, so the test reads the same on H2 (upper-case names) and PostgreSQL
        Map<String, Object> raw = jdbc.sql("select * from expense where id = :id").param("id", id).query().singleRow();
        Map<String, Object> m = new java.util.HashMap<>();
        raw.forEach((k, v) -> m.put(k.toLowerCase(), v));
        return m;
    }

    private long count() {
        return jdbc.sql("select count(*) from expense").query(Long.class).single();
    }
}
