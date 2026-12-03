package com.example.expense;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * What a process drawn in the modeller may use. The modeller offers these in its lists, and the validator
 * refuses anything else, so a manager can rearrange the process but can't make it run arbitrary code.
 *
 *   actions        -> service tasks: each one is a fixed, reviewed expression on a Spring bean (ExpenseActions)
 *   groups         -> candidate groups for user tasks
 *   startVariables -> variables every instance starts with (ExpenseService.submit)
 *
 * In the target architecture this becomes the StepCatalog extension point (docs/poc-architecture.md).
 */
@Component
public class ProcessModelCatalog {

    /** A service task step. outputs: variables it sets, which later conditions may read. */
    public record Action(String id, String label, String expression, List<String> outputs) {}

    public record Variable(String name, String type, String source) {}

    private static final List<Action> ACTIONS = List.of(
            new Action("auto-approve", "Auto-approve the expense",
                    "${expenseActions.autoApprove(execution)}", List.of("approved")),
            new Action("notify-approved", "Record and notify: approved",
                    "${expenseActions.notify(execution, 'APPROVED')}", List.of("outcome")),
            new Action("notify-rejected", "Record and notify: rejected",
                    "${expenseActions.notify(execution, 'REJECTED')}", List.of("outcome")));

    private static final List<String> GROUPS = List.of("managers");

    private static final List<Variable> START_VARIABLES = List.of(
            new Variable("expenseId", "number", "start"),
            new Variable("employee", "text", "start"),
            new Variable("amount", "number", "start"),
            new Variable("expenseType", "text", "start"));

    public List<Action> actions() {
        return ACTIONS;
    }

    public Optional<Action> actionByExpression(String expression) {
        if (expression == null) return Optional.empty();
        String normalized = expression.strip();
        return ACTIONS.stream().filter(a -> a.expression().equals(normalized)).findFirst();
    }

    public List<String> groups() {
        return GROUPS;
    }

    public List<Variable> startVariables() {
        return START_VARIABLES;
    }

    public boolean isStartVariable(String name) {
        return START_VARIABLES.stream().anyMatch(v -> v.name().equals(name));
    }
}
