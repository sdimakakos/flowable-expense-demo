package com.example.expense;

import org.flowable.bpmn.converter.BpmnXMLConverter;
import org.flowable.bpmn.model.*;
import org.flowable.bpmn.model.Process;
import org.flowable.validation.ProcessValidator;
import org.flowable.validation.ProcessValidatorFactory;
import org.flowable.validation.ValidationError;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks a BPMN model from the modeller before it is saved as a draft or deployed.
 * The rule: a model may only combine steps the platform already trusts (ProcessModelCatalog) and forms that exist,
 * and every condition must read variables that something actually sets. Concretely:
 *
 *   - the XML parses (no DOCTYPE, schema-valid) and holds exactly one executable process, whose id is the model key
 *   - only start/end events (plain), user tasks, service tasks, exclusive and parallel gateways and sequence flows
 *   - no listeners, scripts, multi-instance or skip expressions: nothing that runs code the catalogue doesn't list
 *   - user task: a candidate group from the catalogue, no fixed assignee, and a formKey that has a Form.io design
 *   - service task: its expression is exactly one catalogue action (no class, delegateExpression or type)
 *   - condition: one ${...} with variables, numbers, 'text', true/false/null, comparisons, and/or/not, parentheses;
 *     no method calls or properties (so no beans, no execution)
 *   - every variable a condition reads is set by something: the start, a catalogue action, or a form field
 *   - variables read right after a user task are required, editable fields of its form (same rule as the form builder)
 *   - every step has a way in (except start events) and a way out (except end events)
 *   - exclusive gateway with several outgoing flows: a default flow, and a condition on each of the others
 *   - and what Flowable's own process validator reports (the engine would refuse to deploy it)
 */
@Component
public class ProcessModelValidator {

    /** elementId: the BPMN element to highlight, or null for the whole model */
    public record Problem(String elementId, String message) {
        @Override
        public String toString() {
            return elementId == null ? message : elementId + ": " + message;
        }
    }

    public static final Pattern VALID_KEY = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{0,63}");
    public static final int MAX_XML_CHARS = 1_000_000;

    private static final Set<Class<?>> ALLOWED = Set.of(StartEvent.class, EndEvent.class, UserTask.class,
            ServiceTask.class, ExclusiveGateway.class, ParallelGateway.class, SequenceFlow.class);

    private final ProcessModelCatalog catalog;
    private final FormDefinitionService forms;
    private final ProcessValidator engineValidator = new ProcessValidatorFactory().createDefaultProcessValidator();

    public ProcessModelValidator(ProcessModelCatalog catalog, FormDefinitionService forms) {
        this.catalog = catalog;
        this.forms = forms;
    }

    public static void checkKey(String key) {
        if (key == null || !VALID_KEY.matcher(key).matches()) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "process key: starts with a letter, then letters, digits, '_' or '-', up to 64 characters");
        }
    }

    /** Parses the XML; null with a problem added if it can't. */
    public BpmnModel parse(String xml, List<Problem> problems) {
        if (xml == null || xml.isBlank()) {
            problems.add(new Problem(null, "The model is empty."));
            return null;
        }
        if (xml.length() > MAX_XML_CHARS) {
            problems.add(new Problem(null, "The model is too large."));
            return null;
        }
        if (xml.contains("<!DOCTYPE") || xml.contains("<!ENTITY")) {
            problems.add(new Problem(null, "DOCTYPE and entity declarations are not allowed."));
            return null;
        }
        byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
        try {
            // validateSchema = true, enableSafeBpmnXml = true (external entities off, secure processing)
            return new BpmnXMLConverter().convertToBpmnModel(() -> new ByteArrayInputStream(bytes), true, true);
        } catch (RuntimeException e) {
            problems.add(new Problem(null, "Not valid BPMN 2.0 XML: " + rootMessage(e)));
            return null;
        }
    }

    public List<Problem> validate(String key, String xml) {
        List<Problem> problems = new ArrayList<>();
        BpmnModel model = parse(xml, problems);
        if (model == null) return problems;

        if (model.getProcesses().size() != 1) {
            problems.add(new Problem(null, "The model must contain exactly one process (pools and collaborations are not supported)."));
            return problems;
        }
        Process process = model.getProcesses().get(0);
        if (!key.equals(process.getId())) {
            problems.add(new Problem(process.getId(), "The process id must be '" + key + "' (the model key)."));
        }
        if (!process.isExecutable()) {
            problems.add(new Problem(process.getId(), "The process must be executable (isExecutable=\"true\")."));
        }
        if (!process.getExecutionListeners().isEmpty() || !process.getEventListeners().isEmpty()) {
            problems.add(new Problem(process.getId(), "Process listeners are not allowed."));
        }

        Map<String, FormIoForm> formsUsed = new HashMap<>();
        Set<String> sources = new TreeSet<>();
        catalog.startVariables().forEach(v -> sources.add(v.name()));

        for (FlowElement element : process.getFlowElements()) {
            String id = element.getId();
            if (!ALLOWED.contains(element.getClass())) {
                problems.add(new Problem(id, describe(element) + " is not supported by the modeller: use start/end events, "
                        + "user tasks, service tasks, exclusive or parallel gateways."));
                continue;
            }
            if (!element.getExecutionListeners().isEmpty()) {
                problems.add(new Problem(id, "Execution listeners are not allowed."));
            }
            if (element instanceof Activity activity && activity.getLoopCharacteristics() != null) {
                problems.add(new Problem(id, "Multi-instance is not supported."));
            }
            switch (element) {
                case StartEvent start -> {
                    if (!start.getEventDefinitions().isEmpty()) {
                        problems.add(new Problem(id, "Only a plain start event is supported (no timer, message or signal)."));
                    }
                }
                case EndEvent end -> {
                    if (!end.getEventDefinitions().isEmpty()) {
                        problems.add(new Problem(id, "Only a plain end event is supported (no error, terminate or signal)."));
                    }
                }
                case UserTask task -> checkUserTask(task, problems, formsUsed, sources);
                case ServiceTask task -> checkServiceTask(task, problems, sources);
                case SequenceFlow flow -> {
                    if (flow.getSkipExpression() != null) problems.add(new Problem(id, "Skip expressions are not allowed."));
                }
                default -> { }
            }
        }

        // Conditions: grammar first, then every variable needs a source
        for (SequenceFlow flow : process.findFlowElementsOfType(SequenceFlow.class)) {
            String condition = flow.getConditionExpression();
            if (condition == null || condition.isBlank()) continue;
            Set<String> vars = new TreeSet<>();
            String error = parseCondition(condition, vars);
            if (error != null) {
                problems.add(new Problem(flow.getId(), "Condition " + condition.strip() + ": " + error));
                continue;
            }
            for (String v : vars) {
                if (!sources.contains(v)) {
                    problems.add(new Problem(flow.getId(), "Condition " + condition.strip() + " reads '" + v
                            + "', but nothing sets it: not a start variable, an action output or a form field."));
                }
            }
        }

        // Every step is reachable and leads somewhere
        for (FlowNode node : process.findFlowElementsOfType(FlowNode.class)) {
            if (!(node instanceof StartEvent) && node.getIncomingFlows().isEmpty()) {
                problems.add(new Problem(node.getId(), "'" + label(node) + "' has no incoming flow, so it never runs."));
            }
            if (!(node instanceof EndEvent) && node.getOutgoingFlows().isEmpty()) {
                problems.add(new Problem(node.getId(), "'" + label(node) + "' has no outgoing flow: connect it to the next step or an end event."));
            }
        }

        // Exclusive gateways: several ways out -> each one decided, and a default so no instance gets stuck
        // (the server can't prove that conditions like amount <= 100 / amount >= 200 cover every value)
        for (ExclusiveGateway gateway : process.findFlowElementsOfType(ExclusiveGateway.class)) {
            if (gateway.getOutgoingFlows().size() < 2) continue;
            if (gateway.getDefaultFlow() == null || gateway.getDefaultFlow().isBlank()) {
                problems.add(new Problem(gateway.getId(), "Gateway '" + label(gateway) + "' needs a default flow, "
                        + "taken when no condition is true; otherwise an instance can get stuck there."));
            }
            for (SequenceFlow out : gateway.getOutgoingFlows()) {
                boolean hasCondition = out.getConditionExpression() != null && !out.getConditionExpression().isBlank();
                if (!hasCondition && !out.getId().equals(gateway.getDefaultFlow())) {
                    problems.add(new Problem(out.getId(), "This flow leaves gateway '" + label(gateway)
                            + "' without a condition: add one, or make it the default flow."));
                }
            }
        }

        // What the form builder checks from the other side: a decision after a task needs a required, editable field
        for (UserTask task : process.findFlowElementsOfType(UserTask.class)) {
            FormIoForm form = formsUsed.get(task.getFormKey());
            if (form == null) continue;
            for (String v : FormDefinitionService.variablesReadAfter(task)) {
                if (catalog.isStartVariable(v)) continue;
                FormIoForm.Field f = form.fields().get(v);
                String why = "The process reads '" + v + "' right after '" + label(task) + "'";
                if (f == null) problems.add(new Problem(task.getId(), why + ", but form '" + task.getFormKey() + "' has no such field."));
                else if (!f.editable()) problems.add(new Problem(task.getId(), why + ": field '" + v + "' of form '" + task.getFormKey() + "' is Disabled."));
                else if (!f.required()) problems.add(new Problem(task.getId(), why + ": field '" + v + "' of form '" + task.getFormKey() + "' is not Required."));
            }
        }

        // Flowable's own checks: what the engine would refuse at deployment
        for (ValidationError e : engineValidator.validate(model)) {
            if (!e.isWarning()) problems.add(new Problem(e.getActivityId(), e.getDefaultDescription()));
        }
        return dedupe(problems);
    }

    private void checkUserTask(UserTask task, List<Problem> problems, Map<String, FormIoForm> formsUsed, Set<String> sources) {
        String id = task.getId();
        if (!task.getTaskListeners().isEmpty()) problems.add(new Problem(id, "Task listeners are not allowed."));
        if (task.getSkipExpression() != null) problems.add(new Problem(id, "Skip expressions are not allowed."));
        if (task.getAssignee() != null || task.getOwner() != null || !task.getCandidateUsers().isEmpty()) {
            problems.add(new Problem(id, "Assign tasks to a group, not to a person."));
        }
        if (task.getCandidateGroups().isEmpty()) {
            problems.add(new Problem(id, "Choose the group that works on this task."));
        }
        for (String group : task.getCandidateGroups()) {
            if (!catalog.groups().contains(group)) {
                problems.add(new Problem(id, "Unknown group '" + group + "': choose one of " + catalog.groups() + "."));
            }
        }
        for (String value : Arrays.asList(task.getDueDate(), task.getPriority(), task.getCategory())) {
            if (value != null && (value.contains("${") || value.contains("#{"))) {
                problems.add(new Problem(id, "Expressions are not allowed in due date, priority or category."));
            }
        }
        if (!task.getFormProperties().isEmpty()) {
            problems.add(new Problem(id, "Fields belong in the Form.io design, not in the BPMN (flowable:formProperty)."));
        }
        String formKey = task.getFormKey();
        if (formKey == null || formKey.isBlank()) {
            problems.add(new Problem(id, "Choose the form for this task."));
            return;
        }
        Optional<FormIoForm> form = loadForm(formKey);
        if (form.isEmpty()) {
            problems.add(new Problem(id, "Form '" + formKey + "' doesn't exist: design it in the form builder first."));
            return;
        }
        formsUsed.put(formKey, form.get());
        sources.addAll(form.get().editableKeys());
    }

    private void checkServiceTask(ServiceTask task, List<Problem> problems, Set<String> sources) {
        String id = task.getId();
        if (task.getSkipExpression() != null) problems.add(new Problem(id, "Skip expressions are not allowed."));
        if (task.getType() != null) {
            problems.add(new Problem(id, "Service task type '" + task.getType() + "' is not supported: choose an action."));
            return;
        }
        if (!ImplementationType.IMPLEMENTATION_TYPE_EXPRESSION.equals(task.getImplementationType())) {
            problems.add(new Problem(id, "Choose one of the actions for this service task (Java classes and delegate expressions are not allowed)."));
            return;
        }
        if (!task.getFieldExtensions().isEmpty() || task.getResultVariableName() != null) {
            problems.add(new Problem(id, "Field injection and result variables are not allowed."));
        }
        catalog.actionByExpression(task.getImplementation()).ifPresentOrElse(
                action -> sources.addAll(action.outputs()),
                () -> problems.add(new Problem(id, "Expression " + task.getImplementation()
                        + " is not one of the actions: choose an action from the list.")));
    }

    private Optional<FormIoForm> loadForm(String formKey) {
        try {
            return Optional.of(FormIoForm.parse(forms.get(formKey, null).schema()));
        } catch (ResponseStatusException e) {
            return Optional.empty();   // unknown or malformed key
        }
    }

    // ---------------------------------------------------------------- conditions

    private static final Pattern WHOLE = Pattern.compile("\\s*\\$\\{([^{}]*)}\\s*");
    private static final Pattern TOKEN = Pattern.compile(
            "(?<ws>\\s+)|(?<id>[A-Za-z_]\\w*)|(?<num>\\d+(?:\\.\\d+)?)|(?<str>'[^'\\\\]*')"
            + "|(?<op>==|!=|<=|>=|&&|\\|\\||[<>!()])");
    private static final Set<String> KEYWORDS = Set.of(
            "true", "false", "null", "and", "or", "not", "eq", "ne", "lt", "gt", "le", "ge");

    /** Adds the variables the condition reads; returns null if it is allowed, else why not. */
    static String parseCondition(String condition, Set<String> vars) {
        Matcher whole = WHOLE.matcher(condition);
        if (!whole.matches()) return "write it as one ${...} expression.";
        String body = whole.group(1);
        if (body.isBlank()) return "the expression is empty.";
        Matcher m = TOKEN.matcher(body);
        int pos = 0;
        while (pos < body.length()) {
            m.region(pos, body.length());
            if (!m.lookingAt()) return "'" + body.substring(pos).strip() + "' is not allowed here.";
            String id = m.group("id");
            if (id != null) {
                String rest = body.substring(m.end()).stripLeading();
                if (!rest.isEmpty() && "(.[".indexOf(rest.charAt(0)) >= 0) {
                    return "method calls and properties are not allowed ('" + id + rest.charAt(0) + "').";
                }
                if (id.equals("execution") || id.equals("task")) return "'" + id + "' is not allowed in conditions.";
                if (!KEYWORDS.contains(id)) vars.add(id);
            }
            pos = m.end();
        }
        return null;
    }

    // ---------------------------------------------------------------- helpers

    private static String describe(FlowElement e) {
        String type = e.getClass().getSimpleName().replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase(Locale.ROOT);
        return (type.isEmpty() ? "This element" : Character.toUpperCase(type.charAt(0)) + type.substring(1))
                + " '" + label(e) + "'";
    }

    private static String label(FlowElement e) {
        return e.getName() != null && !e.getName().isBlank() ? e.getName() : e.getId();
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
        return msg.length() > 300 ? msg.substring(0, 300) + "..." : msg;
    }

    private static List<Problem> dedupe(List<Problem> problems) {
        return new ArrayList<>(new LinkedHashSet<>(problems));
    }
}
