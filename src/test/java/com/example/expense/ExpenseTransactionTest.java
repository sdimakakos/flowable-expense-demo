package com.example.expense;

import org.flowable.engine.RuntimeService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;

/**
 * The expense row and the Flowable process commit or roll back together:
 * if starting the process fails, the row inserted just before it must disappear too.
 */
@SpringBootTest
class ExpenseTransactionTest {

    @SpyBean RuntimeService runtimeService;
    @Autowired ExpenseService expenseService;
    @Autowired JdbcClient jdbc;

    @Test
    void failedProcessStartRollsBackTheExpenseRow() {
        doThrow(new IllegalStateException("simulated engine failure"))
                .when(runtimeService).startProcessInstanceByKey(anyString(), anyMap());
        long before = count();

        assertThrows(IllegalStateException.class,
                () -> expenseService.submit("anna", ExpenseType.TRAVEL, new BigDecimal("250"), "Taxi"));

        assertEquals(before, count(), "no expense row without a process");
    }

    private long count() {
        return jdbc.sql("select count(*) from expense").query(Long.class).single();
    }
}
