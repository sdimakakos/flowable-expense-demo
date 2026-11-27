package com.example.expense;

import org.flowable.engine.delegate.DelegateExecution;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Java code called by the service tasks in the BPMN.
 * The bean name "expenseActions" is what the BPMN expressions refer to.
 * Runs inside Flowable's transaction, so the expense row update commits together with the process step.
 */
@Component("expenseActions")
public class ExpenseActions {

    private static final Logger log = LoggerFactory.getLogger(ExpenseActions.class);

    private final ExpenseRepository expenses;

    public ExpenseActions(ExpenseRepository expenses) {
        this.expenses = expenses;
    }

    public void autoApprove(DelegateExecution execution) {
        log.info("Auto-approving expense of {} for {}",
                execution.getVariable("amount"), execution.getVariable("employee"));
        execution.setVariable("approved", true);
    }

    public void notify(DelegateExecution execution, String outcome) {
        // In a real app this could send an email, call another system, etc.
        execution.setVariable("outcome", outcome);

        // Processes started before the expense table existed have no expenseId: nothing to update
        Object expenseId = execution.getVariable("expenseId");
        if (expenseId != null) {
            String decidedBy = (String) execution.getVariable("decidedBy");   // null when auto-approved
            expenses.decide(((Number) expenseId).longValue(), ExpenseStatus.valueOf(outcome), decidedBy);
        }

        log.info(">>> Expense {} ({}, {}) for {} was {}",
                expenseId,
                execution.getVariable("expenseType"),
                execution.getVariable("amount"),
                execution.getVariable("employee"),
                outcome);
    }
}
