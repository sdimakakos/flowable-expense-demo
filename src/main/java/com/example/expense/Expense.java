package com.example.expense;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** One row of the expense table. */
public record Expense(
        long id,
        String processInstanceId,
        String employee,
        ExpenseType expenseType,
        BigDecimal amount,
        String description,
        ExpenseStatus status,
        LocalDateTime createdAt,
        LocalDateTime decidedAt,
        String decidedBy) {
}
