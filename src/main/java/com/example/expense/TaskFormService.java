package com.example.expense;

import com.fasterxml.jackson.databind.JsonNode;
import org.flowable.engine.TaskService;
import org.flowable.task.api.Task;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/**
 * Task forms, described ONLY by their Form.io design (looked up by the task's formKey).
 * The BPMN names the form (flowable:formKey) and declares no fields; this class reads the design,
 * fills it with the task's process variables, and checks submissions against it (FormIoForm.validate).
 *
 * Each task keeps the design version that was current when it was created (FormVersionPinning),
 * so saving a new design never changes the rules for a task that is already waiting.
 */
@Service
public class TaskFormService {

    /** Task-local variable holding the pinned design version (0 = the built-in default). */
    public static final String FORM_VERSION_VARIABLE = "formVersion";

    /**
     * Process variables the server owns. A form may show them (Disabled) but never set them,
     * whatever its design says: saving a design that makes one editable is refused, and submits are checked too.
     */
    public static final Set<String> SERVER_OWNED = Set.of(
            "expenseId", "employee", "amount", "expenseType", "decidedBy", "outcome", FORM_VERSION_VARIABLE);

    public record TaskForm(String taskId, String formKey, int formVersion, JsonNode schema, FormIoForm form) {}

    private final TaskService taskService;
    private final FormDefinitionService forms;

    public TaskFormService(TaskService taskService, FormDefinitionService forms) {
        this.taskService = taskService;
        this.forms = forms;
    }

    /** The task's form: its pinned design version, or the latest for tasks created before pinning existed. */
    public TaskForm load(String taskId) {
        Task task = taskService.createTaskQuery().taskId(taskId).singleResult();
        if (task == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "task not found");
        if (task.getFormKey() == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "this task has no form");

        Object pinned = taskService.getVariableLocal(taskId, FORM_VERSION_VARIABLE);
        FormDefinitionService.StoredForm stored = forms.get(task.getFormKey(),
                pinned instanceof Number n ? n.intValue() : null);
        return new TaskForm(taskId, stored.formKey(), stored.version(), stored.schema(), FormIoForm.parse(stored.schema()));
    }

    /** What the page needs to draw the form: the design, the current values, and which keys it may send back. */
    public Map<String, Object> view(String taskId) {
        TaskForm tf = load(taskId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("taskId", taskId);
        m.put("formKey", tf.formKey());
        m.put("formVersion", tf.formVersion());
        m.put("schema", tf.schema());
        m.put("data", currentValues(taskId, tf.form()));
        m.put("editable", tf.form().editableKeys());
        return m;
    }

    /**
     * Checks the submission against the task's design, stores the values as process variables and completes the task.
     * One transaction: if anything fails, the assignee set here is rolled back too.
     */
    @Transactional
    public Map<String, Object> submit(String taskId, Map<String, ?> submitted, String user) {
        TaskForm tf = load(taskId);
        List<String> owned = submitted.keySet().stream().filter(SERVER_OWNED::contains).sorted().toList();
        if (!owned.isEmpty()) {
            throw new FormValidationException("form not valid",
                    owned.stream().map(k -> "'" + k + "' is set by the server, not by a form").toList());
        }
        Map<String, Object> values = new HashMap<>(tf.form().validate(submitted, currentValues(taskId, tf.form())));
        values.put("decidedBy", user);   // the server decides who decided

        // Who decided: on the task (act_hi_taskinst.assignee_) and, via "decidedBy", on the expense row
        taskService.setAssignee(taskId, user);
        taskService.complete(taskId, values);
        return values;
    }

    private Map<String, Object> currentValues(String taskId, FormIoForm form) {
        return new LinkedHashMap<>(taskService.getVariables(taskId, form.fields().keySet()));
    }
}
