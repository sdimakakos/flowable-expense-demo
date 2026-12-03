package com.example.expense;

import org.flowable.engine.RepositoryService;
import org.flowable.engine.repository.Deployment;
import org.flowable.engine.repository.ProcessDefinition;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Process models for the Process modeller page (bpmn-js, frontend/src/pages/ProcessModellerPage.jsx), by process key.
 *
 *   draft     -> saved in process_model, may be incomplete; the engine doesn't see it
 *   publish   -> validated (ProcessModelValidator), deployed to Flowable as a new version of the process,
 *                recorded in process_publication; the draft is deleted
 *
 * New instances start on the latest version; running instances stay on the version they started with
 * (Flowable's own versioning, as for form designs and FormVersionPinning).
 */
@Service
public class ProcessModelService {

    public record ModelSummary(String key, String name, int latestVersion, boolean hasDraft) {}

    public record Model(String key, String source, String xml, int publishedVersion,
                        String draftUpdatedBy, String draftUpdatedAt) {}

    public record SaveResult(String key, List<ProcessModelValidator.Problem> problems) {}

    public record PublishResult(String key, int version, String processDefinitionId, String deploymentId) {}

    public record Palette(List<ProcessModelCatalog.Action> actions, List<String> groups,
                          List<Map<String, Object>> forms, List<ProcessModelCatalog.Variable> variables) {}

    private final ProcessModelRepository repo;
    private final ProcessModelValidator validator;
    private final ProcessModelCatalog catalog;
    private final FormDefinitionService forms;
    private final RepositoryService repositoryService;

    public ProcessModelService(ProcessModelRepository repo, ProcessModelValidator validator, ProcessModelCatalog catalog,
                               FormDefinitionService forms, RepositoryService repositoryService) {
        this.repo = repo;
        this.validator = validator;
        this.catalog = catalog;
        this.forms = forms;
        this.repositoryService = repositoryService;
    }

    /** Deployed processes and drafts, by key. */
    public List<ModelSummary> list() {
        Map<String, ModelSummary> out = new TreeMap<>();
        for (ProcessDefinition pd : repositoryService.createProcessDefinitionQuery().latestVersion().list()) {
            out.put(pd.getKey(), new ModelSummary(pd.getKey(), pd.getName(), pd.getVersion(), false));
        }
        for (String key : repo.draftKeys()) {
            ModelSummary s = out.get(key);
            out.put(key, s == null ? new ModelSummary(key, null, 0, true)
                                   : new ModelSummary(key, s.name(), s.latestVersion(), true));
        }
        return new ArrayList<>(out.values());
    }

    /** What the modeller may offer: actions, groups, forms and the variables conditions can read. */
    public Palette palette() {
        List<ProcessModelCatalog.Variable> variables = new ArrayList<>(catalog.startVariables());
        Set<String> seen = new HashSet<>();
        variables.forEach(v -> seen.add(v.name()));
        for (ProcessModelCatalog.Action a : catalog.actions()) {
            for (String out : a.outputs()) {
                if (seen.add(out)) variables.add(new ProcessModelCatalog.Variable(out, "value", "action: " + a.id()));
            }
        }
        List<Map<String, Object>> formList = forms.list();
        for (Map<String, Object> f : formList) {
            String key = (String) f.get("formKey");
            FormIoForm form = FormIoForm.parse(forms.get(key, null).schema());
            for (FormIoForm.Field field : form.fields().values()) {
                if (field.editable() && seen.add(field.key())) {
                    variables.add(new ProcessModelCatalog.Variable(field.key(),
                            field.kind().name().toLowerCase(Locale.ROOT), "form: " + key));
                }
            }
        }
        return new Palette(catalog.actions(), catalog.groups(), formList, variables);
    }

    /** The draft if there is one, else the latest deployed version. */
    public Model get(String key) {
        ProcessModelValidator.checkKey(key);
        ProcessDefinition latest = latest(key);
        int version = latest == null ? 0 : latest.getVersion();
        Optional<ProcessModelRepository.Draft> draft = repo.findDraft(key);
        if (draft.isPresent()) {
            ProcessModelRepository.Draft d = draft.get();
            return new Model(key, "draft", d.xml(), version, d.updatedBy(), d.updatedAt().toString());
        }
        if (latest == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "process model not found");
        return new Model(key, "published", deployedXml(latest), version, null, null);
    }

    /** Saves the draft, even if it isn't valid yet, and returns what would stop it from being published. */
    @Transactional
    public SaveResult saveDraft(String key, String xml, String user) {
        ProcessModelValidator.checkKey(key);
        List<ProcessModelValidator.Problem> parse = new ArrayList<>();
        if (validator.parse(xml, parse) == null) throw new ModelValidationException("draft not saved", parse);
        repo.saveDraft(key, xml, user);
        return new SaveResult(key, validator.validate(key, xml));
    }

    public List<ProcessModelValidator.Problem> validate(String key, String xml) {
        ProcessModelValidator.checkKey(key);
        return validator.validate(key, xml);
    }

    /** Validates and deploys; 400 with the problems if it isn't valid. */
    @Transactional
    public PublishResult publish(String key, String xml, String user) {
        ProcessModelValidator.checkKey(key);
        List<ProcessModelValidator.Problem> problems = validator.validate(key, xml);
        if (!problems.isEmpty()) throw new ModelValidationException("process not published", problems);

        Deployment deployment = repositoryService.createDeployment()
                .name("modeler: " + key)
                .key(key)
                .addString(key + ".bpmn20.xml", xml)
                .deploy();
        ProcessDefinition pd = repositoryService.createProcessDefinitionQuery()
                .deploymentId(deployment.getId()).processDefinitionKey(key).singleResult();
        repo.addPublication(new ProcessModelRepository.Publication(key, pd.getVersion(), pd.getId(), deployment.getId(),
                null, user));
        repo.deleteDraft(key);
        return new PublishResult(key, pd.getVersion(), pd.getId(), deployment.getId());
    }

    public List<ProcessModelRepository.Publication> publications(String key) {
        ProcessModelValidator.checkKey(key);
        return repo.publications(key);
    }

    @Transactional
    public void discardDraft(String key) {
        ProcessModelValidator.checkKey(key);
        repo.deleteDraft(key);
    }

    private ProcessDefinition latest(String key) {
        return repositoryService.createProcessDefinitionQuery().processDefinitionKey(key).latestVersion().singleResult();
    }

    private String deployedXml(ProcessDefinition pd) {
        try (InputStream in = repositoryService.getResourceAsStream(pd.getDeploymentId(), pd.getResourceName())) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
