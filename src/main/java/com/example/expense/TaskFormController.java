package com.example.expense;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Task forms. The Form.io design is the only description of the form (see TaskFormService):
 * the page draws it with Form.io, and the server checks what comes back against the same design.
 *   GET  /tasks/{taskId}/form  -> {taskId, formKey, formVersion, schema, data, editable}       (MANAGER, see SecurityConfig)
 *                                 schema: the task's Form.io design; data: current values; editable: keys it may send
 *   POST /tasks/{taskId}/form  -> submit the editable fields; completes the task                (MANAGER)
 *                                 body: {"approved": false, "comment": "Over the hotel limit"}
 *                                 400 {"message", "errors": [...]} when the form's checks fail
 */
@RestController
public class TaskFormController {

    private final TaskFormService taskForms;

    public TaskFormController(TaskFormService taskForms) {
        this.taskForms = taskForms;
    }

    @GetMapping("/tasks/{taskId}/form")
    public Map<String, Object> form(@PathVariable String taskId) {
        return taskForms.view(taskId);
    }

    @PostMapping("/tasks/{taskId}/form")
    public Map<String, Object> submit(@PathVariable String taskId, @RequestBody Map<String, Object> values,
                                      Authentication auth) {
        taskForms.submit(taskId, values, auth.getName());
        return Map.of("completed", taskId, "by", auth.getName());
    }
}
