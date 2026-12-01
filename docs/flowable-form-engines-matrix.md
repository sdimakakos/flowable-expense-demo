# Flowable forms: Open Source vs Enterprise

Compiled 2026-11-27 from Flowable's docs and forum, Maven Central and the product jars. Flowable publishes no
official feature table for this, so check details against the version you would actually use or license.

## Which form technology each edition has

| Edition | Form technology | Status |
|---|---|---|
| Open Source **6.x** | Form engine: `.form` JSON definitions, `FormRepositoryService` / `FormService`, form instances | Last release **6.8.1**. Spring Boot 2 only. |
| Open Source **7.x** (this demo uses 7.1.0, with Form.io instead: see the end) | **Form properties** declared in the BPMN (`flowable:formProperty`), read and submitted through the engine's `org.flowable.engine.FormService` | Built into the process engine |
| Open Source **7.x** | `formKey` on start events and user tasks | Just a name your UI can use to choose a screen |
| Open Source **7.x** | `flowable-form-api` / `flowable-form-model` jars | Interfaces and model classes only, with **no engine** behind them. Flowable's Enterprise products implement them. |
| Enterprise (Flowable Work, Design) | Its own form engine with a separate code base. Open Source forms don't carry over. | Commercial |

Checked on Maven Central: `flowable-form-engine`, `flowable-form-spring-configurator` and
`flowable-spring-boot-starter-form` stop at 6.8.1. `flowable-form-api` and `flowable-form-model` continue in 7.x.

## Matrix

✅ included · ⚠️ partial or build it yourself · ❌ not available

| Area | Feature | OSS 7.x form properties | OSS 6.8 form engine | Enterprise |
|---|---|:---:|:---:|:---:|
| **Defining forms** | Where fields are defined | in the BPMN file | `.form` JSON file | Flowable Design |
| | Visual drag-and-drop editor | ❌ | ⚠️ 6.x Modeler app (archived) | ✅ |
| | Reusable sub-forms and fragments | ❌ | ❌ | ✅ |
| | Versioned and deployed with the process | ✅ | ✅ | ✅ |
| **Rendering** | Renders forms on screen | ❌ your UI | ❌ your UI (or the 6.x Task app, archived) | ✅ Work, or the forms frontend library |
| | Layout: panels, tabs, columns | ❌ | ❌ | ✅ |
| | Multi-step wizard forms | ❌ | ❌ | ✅ |
| | Standalone pages (not tied to a task) | ❌ | ❌ | ✅ |
| **Field types** | Text | ✅ `string` | ✅ | ✅ |
| | Whole and decimal numbers | ✅ `long`, `double` | ✅ | ✅ |
| | Yes/no | ✅ `boolean` | ✅ | ✅ |
| | Date | ✅ `date` with a pattern | ✅ | ✅ |
| | Dropdown / radio choice | ✅ `enum` | ✅ | ✅ |
| | Person and group picker | ❌ | ✅ field type only | ✅ with live directory lookup |
| | File upload | ❌ | ✅ via Content engine | ✅ tied into document management |
| | Editable tables and repeating sections | ❌ | ❌ | ✅ |
| | Rich text, image, signature, custom components | ❌ | ❌ | ✅ |
| **Logic** | Read-only fields filled from variables or expressions | ✅ `writable="false"`, `expression` | ✅ | ✅ |
| | Default values | ✅ `default` | ✅ | ✅ |
| | Show, hide or enable fields based on other values | ❌ | ❌ | ✅ |
| | Values that recalculate as the user types | ❌ | ❌ | ✅ |
| | Dropdowns filled from REST services or data objects | ❌ | ❌ | ✅ |
| **Validation** | Required fields, checked by the engine on submit | ✅ | ✅ | ✅ |
| | Type checks (number, date format, enum value) | ✅ | ⚠️ | ✅ |
| | Read-only fields rejected on submit | ✅ | ⚠️ | ✅ |
| | Patterns, min/max, rules across fields | ⚠️ your code | ⚠️ your code | ✅ in the editor |
| **Process integration** | `formKey` on start events and user tasks | ✅ | ✅ | ✅ |
| | Submitting the form completes the task | ✅ `submitTaskFormData` | ✅ `completeTaskWithForm` | ✅ |
| | Outcome buttons (Approve / Reject) | ⚠️ model as `enum` or `boolean` | ✅ | ✅ |
| | Stored record of each submission | ⚠️ as variables; `full` history keeps each value | ✅ form instances | ✅ |
| | Form data mapped to data objects | ❌ | ❌ | ✅ |
| **Other** | Multiple languages | ⚠️ your UI | ⚠️ | ✅ |
| | Field-level permissions (who sees or edits what) | ⚠️ `readable` / `writable` per task | ❌ | ✅ |
| | Accessibility and theming | ⚠️ your UI | ⚠️ | ✅ |
| **Cost / support** | License | Apache 2.0 | Apache 2.0 (unmaintained) | Commercial |

## Things to watch with OSS 7.x form properties

- `submitTaskFormData` stores **any extra keys** sent with the form as process variables.
  A server that passes the request body straight through lets callers overwrite variables such as `amount`.
  Accept only the form's writable fields.
- Values are submitted as strings and converted by type (`"true"` → `Boolean`, `"12.5"` → `Double`).
- There is no form instance table. The submitted values become process variables, and history level `full`
  also keeps each submitted value as a historic detail.

## What this demo does instead

This demo started with form properties and then moved to **Form.io designs as the only description** of a task form:
the BPMN keeps only `flowable:formKey`, the browser draws the design with Form.io, and the server checks submissions
against the same design (`FormIoForm`, `TaskFormService`) before calling `TaskService.complete`. That avoids
describing the fields twice (BPMN and Form.io). See "Task forms (Form.io)" in the README.
