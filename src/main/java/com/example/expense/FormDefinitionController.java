package com.example.expense;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Form.io form designs, by the BPMN's formKey. See FormDefinitionService.
 *   GET /forms                       -> keys the builder can open                  (anyone logged in)
 *   GET /forms/{key}[?version=n]     -> {formKey, version, schema}; latest by default (anyone logged in)
 *   GET /forms/{key}/contract        -> the BPMN form properties for this key       (anyone logged in)
 *   PUT /forms/{key}                 -> save the Form.io schema as a new version    (MANAGER, see SecurityConfig)
 *                                       returns {formKey, version, warnings}
 */
@RestController
@RequestMapping("/forms")
public class FormDefinitionController {

    private final FormDefinitionService forms;

    public FormDefinitionController(FormDefinitionService forms) {
        this.forms = forms;
    }

    @GetMapping
    public List<Map<String, Object>> list() {
        return forms.list();
    }

    @GetMapping("/{key}")
    public Map<String, Object> get(@PathVariable String key, @RequestParam(required = false) Integer version) {
        FormDefinitionService.StoredForm form = forms.get(key, version);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("formKey", form.formKey());
        m.put("version", form.version());   // 0 = built-in default
        m.put("schema", form.schema());
        return m;
    }

    @GetMapping("/{key}/contract")
    public List<FormDefinitionService.ContractField> contract(@PathVariable String key) {
        return forms.contract(key);
    }

    @PutMapping("/{key}")
    public FormDefinitionService.SaveResult save(@PathVariable String key, @RequestBody JsonNode schema,
                                                 Authentication auth) {
        return forms.save(key, schema, auth.getName());
    }
}
