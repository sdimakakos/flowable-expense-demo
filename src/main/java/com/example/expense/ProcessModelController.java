package com.example.expense;

import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Process models for the Process modeller page (frontend/src/pages/ProcessModellerPage.jsx). See ProcessModelService. MANAGER only (SecurityConfig).
 *   GET    /models                      -> deployed processes and drafts
 *   GET    /models/palette              -> actions, groups, forms, variables the modeller may use
 *   GET    /models/{key}                -> {key, source: draft|published, xml, publishedVersion, ...}
 *   PUT    /models/{key}                -> save the BPMN XML (request body) as the draft; returns {key, problems}
 *   DELETE /models/{key}/draft          -> discard the draft
 *   POST   /models/{key}/validate       -> {problems} for the BPMN XML in the body; nothing is saved
 *   POST   /models/{key}/publish        -> validate and deploy as a new version; 400 {message, problems} if refused
 *   GET    /models/{key}/publications   -> who published which version when
 */
@RestController
@RequestMapping("/models")
public class ProcessModelController {

    private final ProcessModelService models;

    public ProcessModelController(ProcessModelService models) {
        this.models = models;
    }

    @GetMapping
    public List<ProcessModelService.ModelSummary> list() {
        return models.list();
    }

    @GetMapping("/palette")
    public ProcessModelService.Palette palette() {
        return models.palette();
    }

    @GetMapping("/{key}")
    public ProcessModelService.Model get(@PathVariable String key) {
        return models.get(key);
    }

    @PutMapping(path = "/{key}", consumes = {MediaType.APPLICATION_XML_VALUE, MediaType.TEXT_XML_VALUE, MediaType.TEXT_PLAIN_VALUE})
    public ProcessModelService.SaveResult save(@PathVariable String key, @RequestBody String xml, Authentication auth) {
        return models.saveDraft(key, xml, auth.getName());
    }

    @DeleteMapping("/{key}/draft")
    public void discard(@PathVariable String key) {
        models.discardDraft(key);
    }

    @PostMapping(path = "/{key}/validate", consumes = {MediaType.APPLICATION_XML_VALUE, MediaType.TEXT_XML_VALUE, MediaType.TEXT_PLAIN_VALUE})
    public Map<String, Object> validate(@PathVariable String key, @RequestBody String xml) {
        return Map.of("problems", models.validate(key, xml));
    }

    @PostMapping(path = "/{key}/publish", consumes = {MediaType.APPLICATION_XML_VALUE, MediaType.TEXT_XML_VALUE, MediaType.TEXT_PLAIN_VALUE})
    public ProcessModelService.PublishResult publish(@PathVariable String key, @RequestBody String xml, Authentication auth) {
        return models.publish(key, xml, auth.getName());
    }

    @GetMapping("/{key}/publications")
    public List<ProcessModelRepository.Publication> publications(@PathVariable String key) {
        return models.publications(key);
    }
}
