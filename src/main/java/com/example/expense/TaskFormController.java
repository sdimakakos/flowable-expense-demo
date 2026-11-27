package com.example.expense;

import org.flowable.common.engine.api.FlowableException;
import org.flowable.engine.FormService;
import org.flowable.engine.TaskService;
import org.flowable.engine.form.FormProperty;
import org.flowable.engine.form.TaskFormData;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Task forms, using the form properties declared on the user task in the BPMN (flowable:formProperty).
 * Flowable 7 Open Source has no separate form engine and no form UI: it describes the fields and checks
 * what is submitted, and the app draws the form.
 *   GET  /tasks/{taskId}/form  -> the form's fields with their current values         (MANAGER, see SecurityConfig)
 *   POST /tasks/{taskId}/form  -> submit the writable fields; completes the task      (MANAGER)
 *                                 body: {"approved": "true", "comment": "OK"}  (values are strings)
 */
@RestController
public class TaskFormController {

    private final FormService formService;
    private final TaskService taskService;

    public TaskFormController(FormService formService, TaskService taskService) {
        this.formService = formService;
        this.taskService = taskService;
    }

    @GetMapping("/tasks/{taskId}/form")
    public Map<String, Object> form(@PathVariable String taskId) {
        TaskFormData form = formService.getTaskFormData(existingTask(taskId));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("taskId", taskId);
        m.put("formKey", form.getFormKey());   // "expense-review": lets a UI pick a screen
        m.put("fields", form.getFormProperties().stream().map(TaskFormController::field).toList());
        return m;
    }

    /**
     * One transaction: if the engine rejects the form (missing required field, bad value),
     * the assignee and decidedBy set just before are rolled back too.
     */
    @PostMapping("/tasks/{taskId}/form")
    @Transactional
    public Map<String, Object> submit(@PathVariable String taskId, @RequestBody Map<String, String> values,
                                      Authentication auth) {
        existingTask(taskId);

        // submitTaskFormData stores any extra key as a process variable, so a caller could otherwise
        // overwrite e.g. "amount" or "decidedBy". Accept only the form's writable fields.
        Set<String> writable = formService.getTaskFormData(taskId).getFormProperties().stream()
                .filter(FormProperty::isWritable)
                .map(FormProperty::getId)
                .collect(Collectors.toSet());
        List<String> notAllowed = values.keySet().stream().filter(k -> !writable.contains(k)).sorted().toList();
        if (!notAllowed.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "not editable on this form: " + notAllowed);
        }

        taskService.setAssignee(taskId, auth.getName());
        taskService.setVariable(taskId, "decidedBy", auth.getName());   // the server decides who decided
        try {
            // Checks required fields and converts each value by its type ("true" -> Boolean),
            // stores them as process variables, then completes the task.
            formService.submitTaskFormData(taskId, values);
        } catch (FlowableException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        return Map.of("completed", taskId, "by", auth.getName());
    }

    private String existingTask(String taskId) {
        if (taskService.createTaskQuery().taskId(taskId).count() == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "task not found");
        }
        return taskId;
    }

    private static Map<String, Object> field(FormProperty p) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("id", p.getId());
        f.put("name", p.getName());
        f.put("type", p.getType().getName());   // string, long, double, boolean, date, enum
        f.put("value", p.getValue());           // current value, as a string
        f.put("readable", p.isReadable());
        f.put("writable", p.isWritable());
        f.put("required", p.isRequired());
        Object choices = p.getType().getInformation("values");        // enum: {id -> label}
        if (choices != null) f.put("values", choices);
        Object datePattern = p.getType().getInformation("datePattern"); // date: e.g. dd/MM/yyyy
        if (datePattern != null) f.put("datePattern", datePattern);
        return f;
    }
}
