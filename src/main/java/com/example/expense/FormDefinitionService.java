package com.example.expense;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.FormProperty;
import org.flowable.bpmn.model.StartEvent;
import org.flowable.bpmn.model.UserTask;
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
import java.util.regex.Pattern;

/**
 * Form.io form designs, looked up by the BPMN's formKey.
 *
 * Two sides, kept apart on purpose:
 *   - The BPMN form properties (flowable:formProperty) are the CONTRACT the server enforces:
 *     which fields exist, which are writable and required, their types. TaskFormController checks submits against it.
 *   - The Form.io schema is only the LOOK: layout, labels, widgets, extra browser-side checks.
 * Saving a design compares the two and returns warnings (see check), so a designer sees mismatches right away.
 */
@Service
public class FormDefinitionService {

    private static final Pattern VALID_KEY = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");
    private static final int MAX_SCHEMA_CHARS = 500_000;

    /** One BPMN form property, as the builder page shows it. values: enum choices (id -> label), else empty. */
    public record ContractField(String id, String name, String type, boolean writable, boolean required,
                                Map<String, String> values) {}

    /** version 0 = the built-in default from src/main/resources/forms/{key}.json */
    public record StoredForm(String formKey, int version, JsonNode schema) {}

    public record SaveResult(String formKey, int version, List<String> warnings) {}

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
        forEachFormElement((key, props) -> entry(out, key).put("usedInBpmn", true));
        return new ArrayList<>(out.values());
    }

    /** The BPMN form properties of every start event / user task (latest process versions) with this formKey. */
    public List<ContractField> contract(String formKey) {
        checkKey(formKey);
        Map<String, ContractField> fields = new LinkedHashMap<>();
        forEachFormElement((key, props) -> {
            if (!key.equals(formKey)) return;
            for (FormProperty p : props) {
                Map<String, String> values = new LinkedHashMap<>();
                if (p.getFormValues() != null) p.getFormValues().forEach(v -> values.put(v.getId(), v.getName()));
                fields.putIfAbsent(p.getId(), new ContractField(p.getId(), p.getName(),
                        p.getType() == null ? "string" : p.getType(), p.isWriteable(), p.isRequired(), values));
            }
        });
        return new ArrayList<>(fields.values());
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
        int version = repo.insert(formKey, json, user);
        return new SaveResult(formKey, version, check(formKey, schema));
    }

    /**
     * Compares a Form.io design with the BPMN form properties for the same formKey.
     * Warnings only: the server enforces the BPMN contract on submit anyway.
     */
    public List<String> check(String formKey, JsonNode schema) {
        List<ContractField> contract = contract(formKey);
        List<String> warnings = new ArrayList<>();
        if (contract.isEmpty()) {
            warnings.add("No start event or user task in the BPMN uses formKey '" + formKey
                    + "' (or it has no form properties): nothing will read this form's values.");
            return warnings;
        }
        Map<String, JsonNode> inputs = inputFields(schema);
        Map<String, ContractField> byId = new HashMap<>();
        contract.forEach(f -> byId.put(f.id(), f));

        for (ContractField f : contract) {
            if (f.writable() && f.required() && !inputs.containsKey(f.id())) {
                warnings.add("Required field '" + f.id() + "' (" + f.name() + ") is missing: the task can't be completed with this form.");
            }
        }
        inputs.forEach((key, component) -> {
            ContractField f = byId.get(key);
            if (f == null) {
                warnings.add("Field '" + key + "' is not a form property in the BPMN: its value will not be saved.");
            } else if (!f.writable() && !component.path("disabled").asBoolean(false)) {
                warnings.add("Field '" + key + "' is read-only in the BPMN: mark it Disabled, changes to it are not saved.");
            }
        });
        return warnings;
    }

    // ---------------------------------------------------------------- helpers

    public static void checkKey(String formKey) {
        if (formKey == null || !VALID_KEY.matcher(formKey).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "form key: lowercase letters, digits and dashes, up to 64 characters");
        }
    }

    /** Input components by key (Property Name in the builder), including those inside panels, columns, tables. */
    static Map<String, JsonNode> inputFields(JsonNode schema) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        collect(schema, out);
        return out;
    }

    private static void collect(JsonNode node, Map<String, JsonNode> out) {
        if (node.isArray()) {
            node.forEach(child -> collect(child, out));
        } else if (node.isObject()) {
            if (node.path("input").asBoolean(false) && node.hasNonNull("key")
                    && !"button".equals(node.path("type").asText())) {
                out.put(node.get("key").asText(), node);
            }
            for (String container : List.of("components", "columns", "rows")) {
                if (node.has(container)) collect(node.get(container), out);
            }
        }
    }

    private void forEachFormElement(BiConsumer<String, List<FormProperty>> action) {
        for (ProcessDefinition pd : repositoryService.createProcessDefinitionQuery().latestVersion().list()) {
            BpmnModel model = repositoryService.getBpmnModel(pd.getId());
            for (org.flowable.bpmn.model.Process process : model.getProcesses()) {
                for (UserTask task : process.findFlowElementsOfType(UserTask.class)) {
                    if (task.getFormKey() != null) action.accept(task.getFormKey(), task.getFormProperties());
                }
                for (StartEvent start : process.findFlowElementsOfType(StartEvent.class)) {
                    if (start.getFormKey() != null) action.accept(start.getFormKey(), start.getFormProperties());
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
