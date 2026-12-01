package com.example.expense;

import org.flowable.engine.TaskService;
import org.flowable.task.api.Task;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * REST API. Expense data comes from the expense table; tasks come from Flowable.
 * Who may call what is set in SecurityConfig.
 *   GET  /me                       -> the logged-in user and their roles
 *   GET  /expense-types            -> the type codes for the form (labels are translated in the React app)
 *   POST /expenses                 -> submit for the logged-in employee                  (EMPLOYEE)
 *   GET  /expenses                 -> own expenses; managers see all
 *   GET  /expenses/{id}            -> one expense (owner or manager)
 *   GET  /tasks?group=managers     -> open tasks for a group, with their expense           (MANAGER)
 *   POST /tasks/{taskId}/complete  -> approve / reject, checked by the task's form          (MANAGER)
 *                                     body: {"approved": true} or {"approved": false, "comment": "..."}
 */
@RestController
public class ExpenseController {

    private final ExpenseService expenseService;
    private final ExpenseRepository expenses;
    private final TaskService taskService;
    private final TaskFormService taskForms;

    public ExpenseController(ExpenseService expenseService, ExpenseRepository expenses, TaskService taskService,
                             TaskFormService taskForms) {
        this.expenseService = expenseService;
        this.expenses = expenses;
        this.taskService = taskService;
        this.taskForms = taskForms;
    }

    /** An unknown expenseType value is rejected by JSON parsing with 400 Bad Request. */
    record ExpenseRequest(BigDecimal amount, ExpenseType expenseType, String description) {}
    record Decision(Boolean approved, String comment) {}

    @GetMapping("/me")
    public Map<String, Object> me(Authentication auth) {
        List<String> roles = auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .map(a -> a.replaceFirst("^ROLE_", ""))
                .sorted()
                .toList();
        return Map.of("username", auth.getName(), "roles", roles);
    }

    @GetMapping("/expense-types")
    public List<String> expenseTypes() {
        return Arrays.stream(ExpenseType.values()).map(Enum::name).toList();
    }

    @PostMapping("/expenses")
    public Expense submit(@RequestBody ExpenseRequest req, Authentication auth) {
        if (req.expenseType() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "expenseType is required");
        }
        if (req.amount() == null || req.amount().signum() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amount must be 0 or more");
        }
        // The employee comes from the login, not from the request
        return expenseService.submit(auth.getName(), req.expenseType(), req.amount(), req.description());
    }

    @GetMapping("/expenses")
    public List<Expense> list(Authentication auth) {
        return isManager(auth) ? expenses.findAll() : expenses.findByEmployee(auth.getName());
    }

    @GetMapping("/expenses/{id}")
    public Expense get(@PathVariable long id, Authentication auth) {
        // Someone else's expense looks the same as a missing one
        return expenses.findById(id)
                .filter(e -> isManager(auth) || e.employee().equals(auth.getName()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "expense not found"));
    }

    @GetMapping("/tasks")
    public List<Map<String, Object>> tasks(@RequestParam(defaultValue = "managers") String group) {
        List<Task> tasks = taskService.createTaskQuery()
                .taskCandidateGroup(group)
                .orderByTaskCreateTime().desc()
                .list();
        return tasks.stream().map(t -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("taskId", t.getId());
            m.put("name", t.getName());
            m.put("processInstanceId", t.getProcessInstanceId());
            m.put("createdAt", t.getCreateTime());
            // null for processes started before the expense table existed
            m.put("expense", expenses.findByProcessInstanceId(t.getProcessInstanceId()).orElse(null));
            return m;
        }).toList();
    }

    /**
     * A shortcut for the task form: the same checks apply (e.g. rejecting needs a comment),
     * because it goes through the task's Form.io design like POST /tasks/{id}/form.
     */
    @PostMapping("/tasks/{taskId}/complete")
    public Map<String, Object> complete(@PathVariable String taskId, @RequestBody Decision decision,
                                        Authentication auth) {
        Map<String, Object> values = new LinkedHashMap<>();
        if (decision.approved() != null) values.put("approved", decision.approved());
        if (decision.comment() != null) values.put("comment", decision.comment());
        taskForms.submit(taskId, values, auth.getName());
        return Map.of("completed", taskId, "approved", decision.approved(), "by", auth.getName());
    }

    private static boolean isManager(Authentication auth) {
        return auth.getAuthorities().stream().anyMatch(a -> "ROLE_MANAGER".equals(a.getAuthority()));
    }
}
