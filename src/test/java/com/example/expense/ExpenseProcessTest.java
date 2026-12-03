package com.example.expense;

import org.flowable.engine.HistoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.task.api.Task;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

// Same test configuration as the MockMvc tests, so all share one Spring context and one H2 database
@SpringBootTest
@AutoConfigureMockMvc
class ExpenseProcessTest {

    @Autowired RuntimeService runtimeService;
    @Autowired TaskService taskService;
    @Autowired HistoryService historyService;

    @Test
    void smallExpenseIsAutoApproved() {
        ProcessInstance pi = runtimeService.startProcessInstanceByKey("expenseApproval",
                Map.of("employee", "anna", "amount", 50.0, "description", "Taxi"));

        assertTrue(pi.isEnded(), "should finish without any human task");
        assertEquals("APPROVED", outcome(pi.getId()));
    }

    @Test
    void largeExpenseNeedsManager() {
        ProcessInstance pi = runtimeService.startProcessInstanceByKey("expenseApproval",
                Map.of("employee", "nikos", "amount", 850.0, "description", "Conference"));

        Task task = taskService.createTaskQuery()
                .processInstanceId(pi.getId())
                .taskCandidateGroup("managers")
                .singleResult();
        assertNotNull(task);
        assertEquals("Review expense", task.getName());

        taskService.complete(task.getId(), Map.of("approved", false));

        assertEquals("REJECTED", outcome(pi.getId()));
    }

    private Object outcome(String processInstanceId) {
        return historyService.createHistoricVariableInstanceQuery()
                .processInstanceId(processInstanceId)
                .variableName("outcome")
                .singleResult()
                .getValue();
    }
}
