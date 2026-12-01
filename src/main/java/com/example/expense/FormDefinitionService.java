package com.example.expense;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flowable.bpmn.model.*;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.repository.ProcessDefinition;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Form.io form designs, looked up by the BPMN's formKey. The design is the only description of a task form:
 * fields, types, required, read-only (Disabled) and rules. See FormIoForm for what the server reads from it.
 *
 * Saving a design is refused when the server couldn't enforce it, or when the process couldn't continue with it:
 *   - features the server can't check (FormIoForm.problems)
 *   - a variable the process reads right after the task (in a gateway condition) has no required, editable field
 *   - a server-owned variable (TaskFormService.SERVER_OWNED) is editable
 * Each save adds a new version; tasks keep the version that was current when they were created (FormVersionPinning).
 */
@Service
public class FormDefinitionService {

    private static final Pattern VALID_KEY = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");
    private static final int MAX_SCHEMA_CHARS = 500_000;

    /** version 0 = the built-in default from src/main/resources/forms/{key}.json */
    public record StoredForm(String formKey, int version, JsonNode schema) {}

    public record SaveResult(String formKey, int version, List<String> warnings) {}

    public record CheckResult(List<String> errors, List<String> warnings) {}

    /**
     * What the BPMN needs from a design with this key.
     * processReads: variables read by conditions right after a task with this formKey: the form must set them.
     */
    public record Requirements(String formKey, boolean usedInBpmn, List<String> processReads, List<String> serverOwned) {}

    private final FormDefinitionRepository repo;
    private final RepositoryService repositoryService;
    private final ObjectMapper mapper;
    private final PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();

    public FormDefinitionService(FormDefinitionRepository repo, RepositoryService repositoryService, ObjectMapper mapper) {
        this.repo = repo;
        this.repositoryService = repositoryService;
        this.mapper = mapper;
    }

    // ---------------------------------------------------------------- read

    /** The latest saved version, else the built-in default. A specific version if given (0 = built-in). */
    public StoredForm get(String formKey, Integer version) {
        checkKey(formKey);
        Optional<StoredForm> form;
        if (version == null) {
            form = repo.latest(formKey).map(this::toStored).or(() -> builtIn(formKey));
        } else if (version == 0) {
            form = builtIn(formKey);
        } else {
            form = repo.find(formKey, version).map(this::toStored);
        }
        return form.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "form not found"));
    }

    /** Every key the builder can open: built-in defaults, saved designs and formKeys used in the BPMN. */
    public List<Map<String, Object>> list() {
        Map<String, Map<String, Object>> out = new TreeMap<>();
        try {
            for (Resource r : resolver.getResources("classpath*:forms/*.json")) {
                String key = Objects.requireNonNull(r.getFilename()).replaceFirst("\\.json$", "");
                if (VALID_KEY.matcher(key).matches()) entry(out, key).put("builtIn", true);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        repo.latestVersions().forEach((key, v) -> entry(out, key).put("latestVersion", v));
        forEachFormElement((key, element) -> entry(out, key).put("usedInBpmn", true));
        return new ArrayList<>(out.values());
    }

    /** What the latest process versions need from a design with this key. */
    public Requirements requirements(String formKey) {
        checkKey(formKey);
        boolean[] used = {false};
        Set<String> reads = new TreeSet<>();
        forEachFormElement((key, element) -> {
            if (!key.equals(formKey)) return;
            used[0] = true;
            if (element instanceof FlowNode node) reads.addAll(variablesReadAfter(node));
        });
        return new Requirements(formKey, used[0], List.copyOf(reads), new TreeSet<>(TaskFormService.SERVER_OWNED).stream().toList());
    }

    // ---------------------------------------------------------------- write

    @Transactional
    public SaveResult save(String formKey, JsonNode schema, String user) {
        checkKey(formKey);
        if (schema == null || !schema.path("components").isArray()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "not a Form.io schema: 'components' array missing");
        }
        String json = schema.toString();
        if (json.length() > MAX_SCHEMA_CHARS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "form is too large");
        }
        CheckResult check = check(formKey, schema);
        if (!check.errors().isEmpty()) throw new FormValidationException("form not saved", check.errors());

        int version = repo.insert(formKey, json, user);
        return new SaveResult(formKey, version, check.warnings());
    }

    /** Errors: the design can't be saved. Warnings: it can, but something looks off. */
    public CheckResult check(String formKey, JsonNode schema) {
        FormIoForm form = FormIoForm.parse(schema);
        List<String> errors = new ArrayList<>(form.problems());
        List<String> warnings = new ArrayList<>();
        Requirements req = requirements(formKey);

        if (!req.usedInBpmn()) {
            warnings.add("No user task or start event in the BPMN uses formKey '" + formKey + "': no task will show this form.");
        }
        Map<String, FormIoForm.Field> fields = form.fields();
        for (String variable : req.processReads()) {
            FormIoForm.Field f = fields.get(variable);
            String why = "The process reads '" + variable + "' right after this task (in a gateway condition)";
            if (f == null) errors.add(why + ": add a required field with that Property Name.");
            else if (!f.editable()) errors.add(why + ": field '" + variable + "' must not be Disabled.");
            else if (!f.required()) errors.add(why + ": mark field '" + variable + "' Required.");
        }
        for (FormIoForm.Field f : fields.values()) {
            if (f.editable() && TaskFormService.SERVER_OWNED.contains(f.key())) {
                errors.add("Field '" + f.key() + "' is set by the server: mark it Disabled (it can be shown, not changed).");
            }
        }
        return new CheckResult(errors, warnings);
    }

    // ---------------------------------------------------------------- helpers

    public static void checkKey(String formKey) {
        if (formKey == null || !VALID_KEY.matcher(formKey).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "form key: lowercase letters, digits and dashes, up to 64 characters");
        }
    }

    private static final Pattern EXPRESSION = Pattern.compile("\\$\\{(.*?)}", Pattern.DOTALL);
    private static final Pattern STRING_LITERAL = Pattern.compile("'(?:[^'\\\\]|\\\\.)*'|\"(?:[^\"\\\\]|\\\\.)*\"");
    // A name not preceded by '.' or a letter, and not followed by '(' or '.': a variable, not a method or property
    private static final Pattern IDENTIFIER = Pattern.compile("(?<![\\w.])([A-Za-z_]\\w*)(?!\\s*[(.]|\\w)");
    private static final Set<String> EL_WORDS = Set.of("true", "false", "null", "empty", "not", "and", "or",
            "eq", "ne", "lt", "gt", "le", "ge", "div", "mod", "instanceof", "execution", "task");

    /**
     * Variables read by the conditions that decide where the process goes after this task:
     * conditions on its own outgoing flows, and on the flows leaving a gateway right after it.
     */
    static Set<String> variablesReadAfter(FlowNode node) {
        Set<String> out = new TreeSet<>();
        for (SequenceFlow flow : node.getOutgoingFlows()) {
            addVariables(flow.getConditionExpression(), out);
            if (flow.getTargetFlowElement() instanceof Gateway gateway) {
                gateway.getOutgoingFlows().forEach(f -> addVariables(f.getConditionExpression(), out));
            }
        }
        return out;
    }

    static void addVariables(String expression, Set<String> out) {
        if (expression == null) return;
        Matcher el = EXPRESSION.matcher(expression);
        while (el.find()) {
            String body = STRING_LITERAL.matcher(el.group(1)).replaceAll(" ");
            Matcher id = IDENTIFIER.matcher(body);
            while (id.find()) {
                if (!EL_WORDS.contains(id.group(1))) out.add(id.group(1));
            }
        }
    }

    private void forEachFormElement(BiConsumer<String, FlowElement> action) {
        for (ProcessDefinition pd : repositoryService.createProcessDefinitionQuery().latestVersion().list()) {
            BpmnModel model = repositoryService.getBpmnModel(pd.getId());
            for (org.flowable.bpmn.model.Process process : model.getProcesses()) {
                for (UserTask task : process.findFlowElementsOfType(UserTask.class)) {
                    if (task.getFormKey() != null) action.accept(task.getFormKey(), task);
                }
                for (StartEvent start : process.findFlowElementsOfType(StartEvent.class)) {
                    if (start.getFormKey() != null) action.accept(start.getFormKey(), start);
                }
            }
        }
    }

    private Optional<StoredForm> builtIn(String formKey) {
        Resource r = resolver.getResource("classpath:forms/" + formKey + ".json");
        if (!r.exists()) return Optional.empty();
        try (InputStream in = r.getInputStream()) {
            return Optional.of(new StoredForm(formKey, 0, mapper.readTree(in)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private StoredForm toStored(FormDefinitionRepository.Row row) {
        try {
            return new StoredForm(row.formKey(), row.version(), mapper.readTree(row.schemaJson()));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("stored form " + row.formKey() + " v" + row.version() + " is not valid JSON", e);
        }
    }

    private static Map<String, Object> entry(Map<String, Map<String, Object>> out, String key) {
        return out.computeIfAbsent(key, k -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("formKey", k);
            m.put("latestVersion", 0);
            m.put("builtIn", false);
            m.put("usedInBpmn", false);
            return m;
        });
    }
}
