package com.example.expense;

import org.flowable.engine.IdentityService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.runtime.ProcessInstance;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Keeps the expense table and the Flowable process in step.
 * Both use the same DataSource and transaction manager, so they commit or roll back together:
 * there is never an expense row without a process, or a process without an expense row.
 */
@Service
public class ExpenseService {

    private final ExpenseRepository expenses;
    private final RuntimeService runtimeService;
    private final IdentityService identityService;

    public ExpenseService(ExpenseRepository expenses, RuntimeService runtimeService, IdentityService identityService) {
        this.expenses = expenses;
        this.runtimeService = runtimeService;
        this.identityService = identityService;
    }

    @Transactional
    public Expense submit(String employee, ExpenseType type, BigDecimal amount, String description) {
        long id = expenses.insert(employee, type, amount, description);

        // Flowable records this user as the process starter (act_hi_procinst.start_user_id_)
        identityService.setAuthenticatedUserId(employee);
        try {
            // The process only gets what it needs: the link back to the row, and what the BPMN reads.
            // Small amounts are auto-approved right here, inside this call and this transaction.
            ProcessInstance pi = runtimeService.startProcessInstanceByKey("expenseApproval", Map.of(
                    "expenseId", id,
                    "employee", employee,
                    "amount", amount.doubleValue(),      // the gateway compares ${amount <= 100}
                    "expenseType", type.name()));         // available for routing by type later
            expenses.linkProcess(id, pi.getId());
        } finally {
            identityService.setAuthenticatedUserId(null);
        }
        return expenses.findById(id).orElseThrow();
    }
}
