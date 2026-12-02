# Flowable designer kit: PoC architecture

Status: **draft for review** · Working name: `flowkit` (placeholder, rename freely)

Audience views (open in a browser): [executive overview](diagrams/flowkit-executive.html) · [concept](diagrams/flowkit-concept.html) ·
[delivery plan](diagrams/flowkit-delivery.html) · [technical architecture](diagrams/flowkit-architecture.html)

## 1. Goal

Give our Flowable 7 applications what Flowable Enterprise sells as Design, without a licence:

- **Dynamic forms**: business users design task forms in the browser (Form.io); the server enforces them.
- **Dynamic processes**: business users draw and publish processes in the browser (bpmn.io), from a catalogue
  of steps that developers provide; the server refuses anything it can't run safely.
- **Drop-in adoption**: an existing Spring Boot 3 + React + Flowable 7 project adds only the modules it needs and
  switches tasks over one at a time; hand-coded task screens keep working meanwhile.
- **Phased and modular**: delivered in phases; each phase releases independent, reusable modules that are useful
  before the later phases exist (section 9).
- **Import from Flowable 6**: production installations keep their processes and get their existing forms converted
  automatically, with proof on real data that the converted forms behave the same (D11, section 5).

The PoC proves this in a new repository, starting from the form solution already working in `flowable_demo`.

## 2. Constraints from the target projects

| Constraint | Consequence |
|---|---|
| Flowable 7.x | Starter targets Flowable 7.x (7.2 latest). Flowable 8 (Spring Boot 4) is a later build line. |
| Spring Boot 3.x, exact version unknown | Use only APIs available since Spring Boot 3.0 (e.g. `NamedParameterJdbcTemplate`, not `JdbcClient`). |
| Java 17 minimum (Flowable 7) | Compile the libraries for Java 17. Example app may use newer. |
| React front ends, hand-coded task forms | Ship React components; let projects migrate task by task. |
| Each project has its own users and security | The kit brings no users; it plugs into the project's Spring Security. |
| Some production installations still run Flowable 6.x, with `.form` files or `flowable:formProperty` | An import converts their forms into Form.io designs; their BPMN is reused. Upgrading the engine to 7 (Spring Boot 2 → 3) is a prerequisite outside the kit. |

## 3. Key decisions

| # | Decision | Why | Rejected alternative |
|---|---|---|---|
| D1 | **Embedded library**, not a separate service: Spring Boot starters running inside each application | Same transaction as the engine and the app's data; uses the app's security; nothing new to operate | A central "design service" shared by all apps: cross-service transactions, its own auth, one more thing to run |
| D2 | **Form.io** for form design and rendering; the server re-checks every submission against the same design and **refuses designs it can't enforce** | Already proven in `flowable_demo`; one description of a form | Flowable `formProperty` (fields described twice); hand-coded forms (no business editing) |
| D3 | **bpmn-js** for process design, with a Flowable extension and a properties panel limited to what the kit supports | Open source, the standard BPMN editor for the web | Archived Flowable 6.8 Modeler; Flowable Design (licensed) |
| D4 | **Step catalogue**: service tasks in modelled processes can only call steps that developers registered (annotated Spring beans with a parameter schema). No free Java expressions | Lets non-developers build flows; prevents a model from calling arbitrary beans (`${anyBean.anyMethod()}`) | Letting the modeller type expressions: unsafe and needs a developer anyway |
| D5 | **Restricted conditions**: gateway conditions come from a condition builder (variable, operator, value) and are checked on publish | Same reason as D4; conditions remain readable for business users | Free JUEL text |
| D6 | **Drafts in kit tables, published versions in Flowable**: models are edited as drafts; *Publish* checks them and creates a Flowable deployment | Flowable already versions process definitions; running instances stay on their version | Deploying on every save |
| D7 | **Form version pinned per task at creation** (as in `flowable_demo`) | A waiting task never changes rules under the user | Pin per process version (stricter coupling; revisit with release bundles, see 9) |
| D8 | **Kit tables prefixed `fk_`**, created by migrations each module ships for its own tables (Flyway location; plain SQL for others); Flowable's schema is never changed | Flowable owns and upgrades `act_*`; no Flowable table exists for forms; one storage approach for all kit data | Changing `act_*` tables; Flowable's model store for drafts (considered); forms inside deployments (later, with release bundles) |
| D9 | **Configurable REST base path** (default `/flowkit/api`) and roles mapped to the app's authorities | Fits any app's URL and security scheme | Fixed paths and roles |
| D10 | **Independent modules** with one-way dependencies, joined through extension points, released under **one version** (BOM) | Phases ship usable modules; projects take only what they need; no compatibility matrix | One all-in-one starter; separately versioned modules or repositories |
| D11 | **Import Flowable 6 by conversion**: forms (`.form` JSON or `formProperty` XML) become Form.io designs; BPMN is reused, with only its form parts rewritten; results are proved by replaying real task data | One form language in the kit; standard BPMN already runs on Flowable 7; evidence on real cases | Running the 6.x form engine on 7; reading 6.x forms at run time; redrawing every form by hand |

Each decision is explained in full below: the problem, the reasoning, what it costs us, and why each alternative lost.

### D1. Embedded library, not a central service

**Problem.** The kit has to check a form submission and complete the Flowable task, and the host app often updates
its own data in the same step (in `flowable_demo`, submitting an expense inserts a row and starts the process in
one transaction). Each target project already embeds its own Flowable engine with its own database.

**Reasoning.**

- *Transactions.* Embedded, the form check, the task completion and the app's own updates run in one database
  transaction: either all happen or none do. There is no partial state to repair.
- *Security.* The kit runs behind the app's existing `SecurityFilterChain`, so it sees the same logged-in user and
  authorities with no token exchange or second login.
- *Data locality.* Form designs and process models refer to the app's own process variables and steps. They
  are meaningful only inside that app, so storing them next to it costs nothing in sharing.
- *Operations.* Nothing new to deploy, monitor or scale: the kit scales with the app.

**Cost.** Each app carries its own copy, and apps upgrade the kit on their own schedule. Mitigation: semantic
versioning and a compatibility test matrix (success criterion 5).

**Rejected: a central design/form service shared by all apps.**

- Completing a task would span two systems (the service checks, the app's engine completes). Keeping them
  consistent needs distributed transactions or compensation logic: complex and error-prone.
- The service would need its own authentication and to trust each app's users (token propagation, service accounts).
- It would have to reach every app's engine remotely, or all apps would have to share one engine, which is a large
  migration for the existing projects.
- One more highly available component to run, and one release that every project depends on.
- Its main benefit, one place for all designs, has little value because designs are app-specific.

### D2. Form.io, with server re-checks and refusal of unenforceable designs

**Problem.** Business users must design forms in the browser; end users fill them in a React UI; the server must
be able to trust what comes back.

**Reasoning.**

- *Requirements fit.* Form.io's open-source libraries (MIT) give a drag-and-drop builder, a renderer usable from
  React, and a JSON schema the server can read. Its rule language, JSONLogic, is a small language-neutral standard
  that the server evaluates too.
- *Trust.* Anything checked only in the browser can be bypassed with one HTTP call. So the server re-checks every
  submission against the same design: types, required fields, lengths, ranges, patterns, choices, read-only
  fields and JSONLogic rules.
- *No false guarantees.* A rule the server can't evaluate (custom JavaScript, conditional visibility) would be
  enforced in the browser only. Instead of accepting such a design and enforcing it halfway, the server refuses it
  with a reason. Whatever a designer sees in a saved form is guaranteed on the server.
- *Proven.* This works today in `flowable_demo`, with tests (`FormIoFormTest`, `TaskFormTest`, `FormDefinitionTest`).

**Cost.** We maintain a server-side reader for the supported subset of Form.io, and extend it when designers need
more components. Form.io's major versions need an upgrade now and then. We use only the open-source libraries, not
Form.io's commercial hosted platform.

**Rejected alternatives.**

- *Flowable `formProperty`:* fields are declared in the BPMN, while the screen is still built separately, so every
  field is described twice. There's no designer, and only basic types are available.
- *Hand-coded forms:* every change needs a developer and a release. This is the problem we're solving.
- *form-js (bpmn.io):* the strongest alternative, MIT and from the same team as bpmn-js. Lost because it has
  fewer components and validation options, and because our Form.io work is already built and tested. Worth
  revisiting if a single vendor for both editors becomes important.
- *SurveyJS:* its form builder needs a commercial licence. *JSON Forms:* schema-driven, with no mature visual builder.

### D3. bpmn-js for process design

**Problem.** Analysts need to draw and edit executable BPMN in the browser, inside our React apps, restricted to
what the kit can run.

**Reasoning.**

- *Standard.* bpmn-js is the most widely used web BPMN editor (it powers Camunda's modellers and many products).
  It reads and writes standard BPMN 2.0 XML, so the diagrams stay usable in any tool.
- *Extensible where we need it.* Through a "moddle" descriptor we teach it the `flowable:` and `flowkit:`
  attributes. Through the properties panel we decide which fields a user sees, and through the palette we
  decide which elements exist (only those the validator accepts). A smaller palette means fewer ways to build
  something invalid.
- *Embeddable.* A plain JavaScript library, wrapped in a React component like the Form.io builder.

**Cost.** No ready-made Flowable support: we write the Flowable extension and the properties panel (the largest
PoC task). Licence: free, including commercial use, but the bpmn.io logo must stay visible in the editor.

**Rejected alternatives.**

- *Flowable 6.8 Modeler:* archived and unmaintained (no security fixes). It's a separate AngularJS application with its
  own users, and its "publish" deploys to its own engine, not ours.
- *Flowable Design:* part of the licensed Enterprise product, which conflicts with the no-licence-fee constraint.
- *Camunda Desktop Modeler:* a desktop application with Camunda-specific attributes, outside our app and security.
- *Writing our own editor:* months of work to reach what bpmn-js already does.

### D4. Step catalogue instead of free expressions

**Problem.** In Flowable, a service task runs a Java expression or delegate that can call **any** Spring bean in the
app. Business users can't write Java, and shouldn't be able to run arbitrary code.

**Reasoning.**

- *Security.* If publishing a model allowed free expressions, publishing rights would equal code execution rights
  (`${userRepository.deleteAll()}` is a valid expression). With a catalogue, the validator accepts only
  registered step keys, so the worst a model can do is call approved steps in an unwanted order.
- *Usability.* Analysts pick "Send email" from a palette and fill in a generated form (recipient, template), with
  names and descriptions written for them.
- *Errors found early.* An unknown step or missing parameter is rejected at publish time. With expressions, a
  typo only shows up when that step runs in production.
- *Stable contract.* A step is identified by its key and parameters, not its Java class, so developers can
  refactor the code without breaking published models. Each step is unit-tested once and reused everywhere.
- *Standard BPMN.* All modelled service tasks use one generic delegate (`${flowkitStep}`), with the step and its
  parameters in extension elements. The XML stays valid BPMN that plain Flowable runs.

**Cost.** Developers register steps before analysts can use them, so flexibility is limited to the catalogue. That
is the point: new kinds of integration still go through a developer, once.

**Rejected alternatives.**

- *Free expressions in the modeller:* unsafe (above), needs Java and Spring knowledge, and fails late.
- *Class names in the BPMN (`flowable:class`):* exposes implementation details to models, and renaming a class
  breaks every published process that uses it.

### D5. Gateway conditions from a condition builder

**Problem.** Gateway conditions are Flowable expressions too, so they carry the same risk as D4. The kit also
needs to know which variables each gateway reads, so it can check that something provides them.

**Reasoning.**

- *Same safety rule as D4.* A condition like `${someBean.doSomething()}` is still code execution.
- *Analysable.* A structured condition (variable, operator, value, combined with AND/OR) is turned into an
  expression by the kit and read back for editing. The validator knows exactly which variables are read and can
  check that a form, a start variable or a step output provides each one, with a compatible type. This extends
  the existing `/forms/{key}/requirements` check.
- *Readable.* Business users see "amount greater than 100", not `${amount > 100}`.

**Cost.** Complex logic doesn't fit a simple builder. For that, decision tables (DMN) are the planned extension.

**Rejected: free expression text.** Unsafe, unreadable for most business users, and can't be checked reliably
before it runs.

### D6. Drafts in kit tables, published versions in Flowable

**Problem.** Models are edited over time, are often incomplete, and must not affect running work until someone
decides they are ready.

**Reasoning.**

- *Flowable deployments are permanent and versioned.* Every deployment of a process creates a new version that
  anyone can start, and it stays in the history. That suits finished models, not work in progress.
- *Two states, two places.* A draft can change at any time, can be invalid, and is saved often. A publication is
  checked, never changes, and records who published it and when. Keeping drafts in our table and publications in
  Flowable matches each storage to its job.
- *Publish is a gate.* Publishing is where validation runs and where a separate publisher role applies (section 8),
  so a review by a second person can be added later.
- *Running instances are safe.* Flowable keeps each running instance on the version it started with. We rely on
  that instead of building it.

**Cost.** Two concepts for users (save vs publish), and a publication table to keep in step with Flowable's deployments.

**Rejected alternatives.**

- *Deploy on every save:* half-finished models become startable, versions pile up, and there's no point at which
  checks or approval happen.
- *Drafts only in the browser:* lost when the browser's storage is cleared, invisible to colleagues, no history.

### D7. Form version pinned on each task when it's created

**Problem.** Forms change independently of processes (the point of D2), but a task can wait days for a user.

**Reasoning.**

- *Consistency for the user.* A task created under form version 3 is shown and checked with version 3, even if
  version 4 is saved meanwhile. Data entered under the old rules isn't rejected by new ones.
- *Audit.* The task records which form version the decision was made with (task variable `formVersion`).
- *Fast improvements.* New tasks pick up a new form at once, with no process change and no restart.

**Cost.** For a while, two form versions are in use at once, so the server keeps old versions (it already does).

**Rejected alternatives.**

- *Always use the latest version:* rules change under tasks that are already waiting, and you can't reconstruct
  what the user saw.
- *Pin forms to the process version (forms deployed with the BPMN):* every form tweak would need a new process
  deployment. Running instances could never receive a form fix (a typo, a new choice). This stricter coupling suits
  some regulated processes, so it returns later as **release bundles** (section 9).

### D8. Kit tables with the `fk_` prefix; Flowable's schema untouched

**Problem.** The kit stores form versions, process drafts and publish history somewhere in the app's database.

**Reasoning.**

- *Flowable owns `act_*`.* Flowable creates and upgrades these tables itself (`flowable.database-schema-update`).
  Columns or tables we added there could break or be overwritten on a Flowable upgrade. They'd also make
  Flowable's documentation and support answers unreliable for our installations.
- *There is nothing to reuse for forms.* Flowable 7 Open Source has no form tables (the form engine ended with 6.8).
- *One approach for all kit data.* Our own tables have the columns we need (`created_by`, `form_key`, publish
  details), simple SQL queries, and migrations shipped with each module that the app runs like its own.
- *The prefix* prevents clashes with the app's tables and makes kit data easy to find, back up or remove.

**Cost.** A few extra tables per app and migrations to maintain per supported database.

**Rejected or deferred alternatives.**

- *Changing Flowable's tables:* rejected for the upgrade reasons above.
- *Flowable's model store for drafts (`act_re_model`, `RepositoryService.newModel()`):* considered. It was built
  for exactly this (the old Modeler kept drafts there) and needs no new table. Lost for the PoC because:
  - its API is generic, with our data held as opaque bytes and JSON, which makes our queries awkward;
  - it is a leftover from the Modeler era, so its future is less certain;
  - we need our own tables for forms and publish history anyway.

  Can be revisited.
- *Forms deployed inside Flowable deployments:* not rejected but deferred. It's the storage model for release
  bundles (D7, section 9).

### D9. Configurable base path and role mapping

**Problem.** Every target project already has its own URLs, possibly behind a gateway or proxy, and its own way of
naming permissions (`ROLE_MANAGER`, token scopes, LDAP groups).

**Reasoning.**

- *No collisions.* A fixed `/tasks` or `/forms` path may already exist in a host app. A configurable prefix
  (default `/flowkit/api`) avoids that.
- *No forced security changes.* The kit asks the app's security "does this user have authority X?", where X is
  configured per role. The app's login, users and filter chain stay as they are.
- *Supports the adoption goal.* Success criterion 4 (adopt in under a day, without touching security) depends on this.

**Cost.** A few properties to set per app, and documentation for them.

**Rejected alternatives.**

- *Fixed paths and role names:* path collisions, and apps forced to rename roles or add new ones just for the kit.
- *The kit bringing its own security configuration:* would compete with the app's `SecurityFilterChain`, with
  unpredictable ordering, and could weaken or override the app's rules.

### D10. Independent modules, one-way dependencies, one version

**Problem.** The kit is delivered in phases, and projects need different parts of it: some only want forms, some
want task forms but no modeller. A single package would force everything on everyone and could only be released
when all of it is ready.

**Reasoning.**

- *A phase is a set of modules.* Each phase releases modules that work before later phases exist, so projects
  get value from phase 1 onwards (section 9).
- *Depend only on what's needed.* The forms modules have no Flowable dependency, so they can check Form.io
  submissions in any Spring Boot app. Only the bridge module (`taskforms`) joins forms to Flowable.
- *Extension points, not direct calls.* Modules meet through small interfaces in `flowkit-api` (section 4). For example,
  the modeller's publish check runs every installed validation rule: the forms module adds "this form exists",
  the steps module adds "this step exists". A module that isn't installed adds nothing and breaks nothing.
- *Switched on by presence.* Spring Boot auto-configuration activates a module when its dependency is on the
  classpath, so adding a dependency is all a project does. Front-end packages take plug-ins through props.
- *Each module owns its own data, settings and endpoints:* its tables and migrations, its configuration prefix
  (`flowkit.forms.*`) and its URL sub-path. Installing one module never creates another's tables.
- *One version for all modules, imported through a BOM.* Modules are released together, so "which version of
  A works with which version of B" never comes up.

**Cost.** More build modules, extension interfaces to design and keep stable (semantic versioning from phase 1),
a little extra wiring code.

**Rejected alternatives.**

- *One all-in-one starter:* a forms-only project would get the modeller's tables, endpoints and Flowable
  dependency, plus a larger attack surface. Phases couldn't ship separately.
- *Modules versioned or kept in repositories separately:* independent release cycles create a compatibility matrix
  and coordination work. That's premature for one team; modules can be split out later if other teams own them.
- *A service per module:* the D1 arguments apply (transactions, security, operations).
- *Splitting everything from day one:* modules that always ship together may start as one and be split when a
  second consumer needs part of them.

### D11. Import Flowable 6 processes and forms by conversion

**Problem.** Production installations on Flowable 6.x have processes (BPMN XML) and forms in one of two styles:
separate `.form` files (JSON, used by the 6.x form engine) or `flowable:formProperty` elements inside the BPMN (XML).
They must move to the kit without redrawing everything, and we must prove the result behaves the same.

**Reasoning.**

- *BPMN needs no conversion.* It's a standard, and Flowable 7 runs Flowable 6 BPMN with the same `flowable:`
  attributes. bpmn-js opens the same XML. Only the form parts change:
  - with `.form` files, the BPMN already has `flowable:formKey` and stays as it is;
  - with `formProperty`, the elements are removed and replaced by a `flowable:formKey` pointing at the converted design.
- *One converter, two inputs, one output.* `.form` JSON and `formProperty` XML both become a Form.io design, the
  only form language the kit enforces (D2). **Form keys and field IDs are kept**, so process variables, gateway
  conditions and the app's own code don't change.
- *Honest results.* Each form gets a report: converted exactly, approximated, or needs manual work (6.x field types the kit can't
  enforce yet, such as person pickers, uploads or expression fields). The kit never silently weakens a rule (as in D2).
- *Proof on real data.* Unit tests on samples aren't enough for production. The converted forms are checked in
  four layers: design check, same accept/reject decisions as Flowable, replay of real historical submissions
  and waiting tasks on a staging copy, end-to-end with user sign-off (section 5).
- *Offline first.* The converter is plain Java with no engine, so it runs on files from a repository before the
  engine upgrade. Only the replay needs a Flowable 7 staging environment.

**Cost.** A mapping for each 6.x field type and attribute to maintain. A staging copy of production data for the
replay. The engine upgrade from 6 to 7 remains a separate project.

**Rejected alternatives.**

- *Run the 6.x form engine on Flowable 7:* its last release is 6.8.1, built for Spring Boot 2 and `javax.*`, and
  unmaintained. Mixing it into a Spring Boot 3 app is fragile and keeps a dead component alive.
- *Read 6.x form files at run time with a second checker:* two form languages to enforce and to design forever, and
  the business users would still have no builder for the old format.
- *Redraw every form by hand in the builder:* slow, error-prone for large installations, and gives no evidence that
  the new form enforces the same rules. It remains the fallback for forms the report marks as manual.
- *Convert the BPMN into another format:* unnecessary. The standard format already runs on Flowable 7 and opens in bpmn-js.

## 4. Modules and dependencies

### Back-end modules (Maven, Java 17)

```mermaid
flowchart TD
  API["flowkit-api<br/>extension interfaces only"]
  FC["flowkit-forms-core<br/>no Spring, no Flowable"]
  FS["flowkit-forms-starter<br/>Spring, no Flowable"]
  TF["flowkit-taskforms-starter"]
  ST["flowkit-steps-starter"]
  MO["flowkit-modeler-starter"]
  AD["flowkit-admin-starter<br/>phase 5"]
  IC["flowkit-import-core<br/>no Spring, no engine"]
  IS["flowkit-import-starter"]
  FL[("Flowable 7")]
  FS --> FC
  FS --> API
  TF --> FS
  TF --> FL
  ST --> API
  ST --> FL
  MO --> API
  MO --> FL
  AD --> FL
  IC --> FC
  IS --> IC
  IS --> FS
  IS --> API
  IS --> FL
```

Arrows mean "depends on". No module depends on the modeller or on a module from a later phase.

| Module | Phase | Contents | Depends on | Tables | Useful on its own? |
|---|---|---|---|---|---|
| `flowkit-api` | 1 | Extension interfaces and shared value types (below); no logic | nothing | none | Building block |
| `flowkit-forms-core` | 1 | Pure Java: Form.io schema reader and checker (`FormIoForm`), `JsonLogic` | Jackson | none | ✅ Checks Form.io submissions anywhere |
| `flowkit-forms-starter` | 1 | Design versions, built-in defaults, save checks, `/forms` REST | forms-core, api, Spring Boot 3.0+ | `fk_form_definition` | ✅ Form designer with versions in any Spring Boot app |
| `flowkit-taskforms-starter` | 2 | Task form load/submit, server-owned variables, version pinning listener, rules joining forms to processes | forms-starter, Flowable 7.x | none (task variable `formVersion`) | ✅ Replaces hand-coded task screens; no modeller needed |
| `flowkit-steps-starter` | 3 | `@FlowStep`, step registry, generic delegate `flowkitStep`, `/catalogue` REST | api, Flowable 7.x | none | ✅ Reusable, checked steps in hand-written BPMN |
| `flowkit-modeler-starter` | 4 | Drafts, BPMN rules, publish, publish history, `/models` REST | api, Flowable 7.x | `fk_process_model`, `fk_publication` | ⚠️ Alone: flows of user tasks and gateways. Full value with steps and forms |
| `flowkit-import-core` | 2b | Pure Java converter: Flowable 6 `.form` JSON and `formProperty` XML → Form.io designs; BPMN form-part rewrite; conversion report; command-line runner for batch conversion of files | forms-core, `flowable-bpmn-converter` (XML parsing only, no engine) | none | ✅ Converts files offline, even before the engine upgrade |
| `flowkit-import-starter` | 2b (process drafts: 4) | `/import` REST: dry run, apply (forms saved as version 1; processes as modeller drafts when the modeller is installed, otherwise returned for the normal deployment), replay verification on staging | import-core, forms-starter, api, Flowable 7.x | `fk_import_run` | ✅ Imports and verifies in a running app |
| `flowkit-admin-starter` | 5 | Instances, failed jobs, migrations, `/admin` REST | Flowable 7.x | none | ✅ Operations console |
| `flowkit-bom` | 0 | One version for all modules | — | — | Import once per project |

### Extension points (`flowkit-api`)

| Extension point | Provided by | Used by |
|---|---|---|
| `ModelValidationRule`: checks a BPMN draft and returns problems | modeler (BPMN basics, conditions), steps ("step exists, parameters valid"), forms ("form key exists"), taskforms ("a form provides every variable a gateway reads") | modeler's validate and publish |
| `FormDesignRule`: checks a form design before it's saved | taskforms ("required gateway variables present and editable", "server-owned variables read-only") | forms-starter's save |
| `FormCatalog`: lists form keys and their fields | forms-starter | modeler (form picker), taskforms |
| `StepCatalog`: lists steps and parameter schemas | steps-starter | modeler (palette and properties) |
| `ProcessDraftStore`: saves a BPMN as a draft | modeler-starter | import-starter (imported processes become drafts; without the modeller, the import returns the BPMN instead) |

This moves one piece of today's code: in `flowable_demo` the form save check reads the BPMN directly. In the kit,
that check becomes a `FormDesignRule` in `taskforms`, so `forms-starter` stays free of Flowable.

### Front-end packages (npm)

| Package | Phase | Contents | Depends on | Useful on its own? |
|---|---|---|---|---|
| `@flowkit/client` | 1 | API calls; base URL and credentials supplied by the host | nothing | Building block |
| `@flowkit/forms-react` | 1–2 | `<FormBuilder>`, `<FormRenderer>`, `<TaskForm>` | client; peers `react`, `@formio/js` | ✅ |
| `@flowkit/bpmn-flowable` | 4 | bpmn-js extension: `flowable:` / `flowkit:` attributes and properties panel | peer `bpmn-js` | ✅ Any bpmn-js user who targets Flowable |
| `@flowkit/modeler-react` | 4 | `<ProcessModeler>`; forms and steps plugged in through props | client, bpmn-flowable; peer `react` | ⚠️ Like the modeler starter |
| `@flowkit/admin-react` | 5 | Admin screens with a bpmn-js viewer | client | ✅ |

The host app owns routing, layout, login and translations; the components take them as props.

### Runtime view (all modules installed)

```mermaid
flowchart LR
  subgraph Browser["Host app front end (React)"]
    FB["FormBuilder"]
    PM["ProcessModeler"]
    TFC["TaskForm"]
    HC["Existing hand-coded screens"]
  end

  subgraph App["Host Spring Boot 3 app"]
    SEC["App's Spring Security"]
    subgraph Kit["flowkit modules (only those installed)"]
      FS["forms-starter<br/>versions, save checks"]
      TS["taskforms-starter<br/>load, check, complete, pin"]
      CAT["steps-starter<br/>catalogue, generic delegate"]
      MS["modeler-starter<br/>drafts, publish checks"]
    end
    STEPS["App's own @FlowStep beans"]
    ENG["Flowable 7 engine"]
    APPCODE["App's own services and data"]
  end

  DB[("Database<br/>fk_* · act_* · app tables")]

  FB --> SEC
  PM --> SEC
  TFC --> SEC
  HC --> SEC
  SEC --> FS
  SEC --> TS
  SEC --> MS
  SEC --> APPCODE
  MS -->|publish| ENG
  TS -->|complete task| ENG
  ENG -->|runs step| CAT --> STEPS --> APPCODE
  ENG -.->|TASK_CREATED| TS
  FS --> DB
  MS --> DB
  ENG --> DB
  APPCODE --> DB
```

## 5. How the main flows work

### Designing and publishing a process

```mermaid
sequenceDiagram
  actor A as Analyst
  participant PM as ProcessModeler
  participant API as flowkit API
  participant V as BPMN validator
  participant E as Flowable engine
  A->>PM: draw user tasks, gateways, catalogue steps
  PM->>API: GET /catalogue (steps + parameter schemas), GET /forms
  A->>PM: Save
  PM->>API: PUT /models/{key} (draft BPMN XML)
  A->>PM: Publish
  PM->>API: POST /models/{key}/publish
  API->>V: check elements, steps, parameters, conditions, form keys, groups
  alt problems found
    V-->>PM: 400 with a list of problems, shown on the diagram
  else valid
    API->>E: RepositoryService deployment (new process version)
    E-->>PM: published as version n; running instances stay on their version
  end
```

### Running a catalogue step

Modelled service tasks are saved as:

```xml
<serviceTask id="notifyEmployee" name="Notify employee" flowable:delegateExpression="${flowkitStep}">
  <extensionElements>
    <flowkit:step key="send-email">
      <flowkit:param name="to" variable="employeeEmail"/>
      <flowkit:param name="template" value="expense-decided"/>
    </flowkit:step>
  </extensionElements>
</serviceTask>
```

`CatalogStepDelegate` (bean `flowkitStep`) finds the registered step, resolves parameters from constants or
process variables, checks them against the step's schema and calls it. Steps are ordinary Spring beans in the
host app:

```java
@FlowStep(key = "send-email", name = "Send email", description = "Emails a person using a template")
public class SendEmailStep implements Step<SendEmailStep.Params> {
    public record Params(@Required String to, @Required String template) {}
    public StepResult run(Params params, StepContext ctx) { ... }
}
```

The catalogue endpoint publishes each step's name, description and parameter schema; the modeller shows them as a
palette and the properties panel as a generated form.

### Task forms

Unchanged from `flowable_demo`: `GET /tasks/{id}/form` returns the pinned design, current values and editable keys;
`POST /tasks/{id}/form` checks the values against the same design, drops server-owned variables, stores the rest
as process variables and completes the task.

### Importing Flowable 6 processes and forms

```mermaid
flowchart LR
  subgraph In["Flowable 6 installation (read only)"]
    BPMN["process.bpmn20.xml<br/>BPMN XML"]
    FORM[".form files<br/>JSON"]
    FP["flowable:formProperty<br/>inside the BPMN"]
  end
  subgraph Conv["flowkit-import-core (offline)"]
    C["converter"]
    REP["report per form:<br/>exact · approximated · manual"]
  end
  subgraph Out["Kit on Flowable 7"]
    FD["Form.io designs<br/>version 1, same form keys"]
    PB["BPMN, form parts rewritten<br/>(formKey instead of formProperty)"]
    DR["modeller drafts<br/>(when installed)"]
    DEP["normal deployment<br/>(otherwise)"]
  end
  V["Verification on staging<br/>design check · same decisions ·<br/>replay of real data · end to end"]
  FORM --> C
  FP --> C
  BPMN --> C
  C --> REP
  C --> FD
  C --> PB
  PB --> DR
  PB --> DEP
  FD --> V
  PB --> V
```

**Steps.**

1. **Inventory (read only).** Collect the BPMN and form files from the repository or from a copy of production
   (Flowable's deployment resources). List the field types and attributes used, and the variables each gateway reads.
2. **Convert (dry run).** The converter produces the Form.io designs, the rewritten BPMN and a report per form.
   Nothing is saved.
3. **Apply.** Forms are saved as version 1 under their existing form keys. Processes become modeller drafts if the
   modeller is installed, or go through the project's normal deployment otherwise. Running instances of the old
   versions continue unchanged.
4. **Verify on staging** (a restored, anonymised copy of production, after the engine upgrade to 7):

| Check | How | Pass condition |
|---|---|---|
| Design check | Every converted design goes through the normal save checks (`FormDesignRule`) | Accepted; every variable a gateway reads is present and editable |
| Same decisions | Generated submissions per form (valid, missing required, wrong type, value not in list, read-only field changed). For `formProperty` sources, the same inputs also go through Flowable 7's own `FormService.submitTaskFormData` | The kit accepts and rejects exactly where Flowable does |
| Replay | (a) every waiting task loads its current values into the converted form; (b) values submitted on past tasks (Flowable history) are re-checked against the converted form | All waiting tasks load; **no past submission is rejected**, or each difference is explained |
| End to end | Tasks completed through `<TaskForm>`; a business user compares old and new screens | Same gateway outcomes, same variables and types; user sign-off |

**Field mapping (summary).**

| Flowable 6 | Form.io | Result |
|---|---|---|
| `text`, `multi-line-text`, `password` / `string` | Text field, text area, password | Exact |
| `integer` / `long`; `decimal` / `double` | Number (whole numbers: no decimals) | Exact |
| `boolean` | Checkbox or radio | Exact |
| `dropdown`, `radio-buttons` / `enum` | Select, radio with the same values | Exact |
| required, read-only (`writable="false"`), default, placeholder | Required, disabled, default value, placeholder | Exact |
| `date` (with pattern) | Date field, stored as text as in the kit today | Approximated |
| `expression`, `hyperlink`, headline / container | Read-only field or display element; panels for layout | Approximated, or manual for complex expressions |
| `people`, `functional-group`, `upload` | No equivalent the server can enforce yet | Manual; candidates for later modules |

The replay of past submissions depends on what Flowable's history kept: at history level `full`, each task's
submitted values are stored; at lower levels only the latest variable values are, which weakens check (b). The
inventory step records the level per installation.

## 6. Data model (kit tables)

| Table | Module | Purpose | Key columns |
|---|---|---|---|
| `fk_form_definition` | forms-starter | Every saved Form.io design version | `form_key`, `form_version`, `schema_json`, `created_by`, `created_at` |
| `fk_process_model` | modeler-starter | The current draft of each process | `model_key`, `draft_xml`, `updated_by`, `updated_at` |
| `fk_publication` | modeler-starter | What was published, by whom, as which Flowable deployment | `model_key`, `deployment_id`, `process_definition_id`, `published_by`, `published_at` |
| `fk_import_run` | import-starter | Each import or verification run with its report | `run_type` (dry run, apply, verify), `source`, `report_json`, `run_by`, `run_at` |

Each module ships the migrations for its own tables, in its own Flyway location
(`classpath:db/flowkit/forms`, `classpath:db/flowkit/modeler`). Pinned form versions stay as the task variable
`formVersion` (Flowable's tables), as today.

## 7. API (base path configurable)

An endpoint exists only when its module is installed.

| Module | Method | Path | Purpose | Role |
|---|---|---|---|---|
| forms | GET | `/forms`, `/forms/{key}[?version=n]` | List and read designs | authenticated |
| forms | PUT | `/forms/{key}` | Save a new design version (refused if not enforceable) | form designer |
| taskforms | GET | `/forms/{key}/requirements` | Variables the processes need from this form | authenticated |
| taskforms | GET / POST | `/tasks/{id}/form` | Load / submit a task form | task candidate or assignee |
| steps | GET | `/catalogue` | Registered steps and their parameter schemas | process designer |
| modeler | GET / PUT | `/models/{key}` | Read / save a process draft | process designer |
| modeler | POST | `/models/{key}/validate` | Check a draft without publishing | process designer |
| modeler | POST | `/models/{key}/publish` | Check and deploy | process publisher |
| modeler | GET | `/models/{key}/publications` | Publish history | process designer |
| import | POST | `/import?dryRun=true` | Convert uploaded BPMN, `.form` files or a zip; return designs, rewritten BPMN and report | importer |
| import | POST | `/import/apply` | Save converted forms (version 1) and processes (drafts or returned BPMN) | importer |
| import | POST | `/import/verify` | Run the design, decision and replay checks; return the report | importer |
| import | GET | `/import/runs[/{id}]` | Past runs and reports | importer |

## 8. Security

- The kit declares **no users or login**. It uses the app's `SecurityFilterChain` and maps its roles to app
  authorities by configuration.
- Task forms check that the current user may work on the task (candidate user or group, or assignee).
- Server-owned variables (configured per app) can't be set from a form; the "decided by" variable is set from the login.
- Published models can only call catalogue steps and use checked conditions (D4, D5), so publishing rights don't
  amount to running arbitrary code.

Each module reads only its own settings:

```properties
flowkit.base-path=/flowkit/api                              # shared prefix for all module endpoints

flowkit.forms.designer-role=MANAGER                         # forms-starter
flowkit.forms.defaults-location=classpath:forms/

flowkit.taskforms.server-owned-variables=expenseId,amount,employee   # taskforms-starter
flowkit.taskforms.assignee-variable=decidedBy

flowkit.steps.designer-role=PROCESS_DESIGNER                # steps-starter (who may read the catalogue)

flowkit.modeler.designer-role=PROCESS_DESIGNER              # modeler-starter
flowkit.modeler.publisher-role=PROCESS_ADMIN

flowkit.import.role=PROCESS_ADMIN                           # import-starter
flowkit.import.form-key-pattern={processKey}-{taskId}       # form keys created for formProperty tasks
```

## 9. Phases

Each phase ends with released modules, the example app using them, and a project able to adopt them without
waiting for the next phase.

| Phase | Modules | Delivers | Exit criteria | Can projects use it? |
|---|---|---|---|---|
| **0. Foundation** | `flowkit-bom`, build, CI | Repository, Maven and npm builds, compatibility test matrix, example host app (back end and React front end) | CI green on the full matrix (criterion 5) | — |
| **1. Forms** | `flowkit-api`, `forms-core`, `forms-starter`, `@flowkit/client`, `@flowkit/forms-react` (builder, renderer) | The `flowable_demo` form solution as modules, without Flowable | The `flowable_demo` form tests pass in the modules; an app with only `forms-starter` runs with no Flowable on its classpath | ✅ Form designer and server checks |
| **2. Task forms** | `taskforms-starter`, `<TaskForm>` | Task forms, version pinning, the form/process rules | The example app's review task moves from a hand-coded screen to `<TaskForm>` in under a day (criterion 4) | ✅ **First real adoption:** replace hand-coded forms task by task |
| **2b. Import from Flowable 6** | `import-core`, `import-starter` | Converter for `.form` JSON and `formProperty` XML, BPMN form-part rewrite, reports, apply, replay verification | A real Flowable 6 process of each style converts; criterion 7 on a staging copy | ✅ Production installations bring their forms instead of redrawing them |
| **3. Step catalogue** | `steps-starter` | `@FlowStep`, the generic delegate, catalogue endpoint, two sample steps (send email, update record) | A hand-written BPMN runs catalogue steps; wrong parameters fail with a clear message | ✅ Developers use steps in hand-written BPMN |
| **4. Process modeller** | `modeler-starter`, `@flowkit/bpmn-flowable`, `@flowkit/modeler-react` | Drafts, rules from all installed modules, publish, publish history; imported processes open as drafts | Criteria 2 and 3 | ✅ Analysts draw and publish flows |
| **5. Admin** | `admin-starter`, `@flowkit/admin-react` | Running instances on the diagram, failed jobs and retries, version migration | Defined at the start of the phase | ✅ Operations |
| **6. Extensions** | New modules as needed | DMN decision tables (dmn-js), release bundles, export/import between environments, git sync, Flowable 8 / Spring Boot 4 line, multi-tenancy, documents and templates, AI steps | Per extension | As needed |

**The PoC covers phases 0 to 4, including 2b.** Phase 3 depends only on phase 0, so it can run in parallel with
phases 1 and 2. Phase 2b needs phases 1 and 2 (it saves forms and uses their checks) and can run in parallel with 3.
Phases 1 and 2 alone already solve the immediate need: projects with hand-coded forms get a form builder. Phase 2b
extends that to installations still on Flowable 6, once their engine is upgraded.

## 10. PoC repository layout

```
flowkit-poc/
├── backend/
│   ├── pom.xml                             (Maven parent, Java 17)
│   ├── flowkit-bom/
│   ├── flowkit-api/
│   ├── flowkit-forms-core/
│   ├── flowkit-forms-starter/
│   ├── flowkit-taskforms-starter/
│   ├── flowkit-steps-starter/
│   ├── flowkit-modeler-starter/
│   ├── flowkit-import-core/
│   ├── flowkit-import-starter/
│   └── example-app/                        (Spring Boot 3 + Flowable 7: the "host project")
├── samples/flowable6/                      (Flowable 6 processes with .form files and with formProperty)
├── frontend/
│   ├── package.json                        (npm workspaces)
│   ├── packages/
│   │   ├── client/
│   │   ├── forms-react/
│   │   ├── bpmn-flowable/
│   │   └── modeler-react/
│   └── example-app/                        (Vite + React host: one hand-coded screen, one <TaskForm>, designers)
├── docs/ARCHITECTURE.md                    (this document)
└── docker-compose.yml                      (PostgreSQL)
```

One repository and one version for every module (D10). The example app deliberately looks like a target project:
Spring Boot 3, React with a build step, one task still on a hand-coded screen.

## 11. PoC success criteria

1. **Forms:** everything in `flowable_demo` works through the forms and task forms modules and `<TaskForm>` / `<FormBuilder>`.
2. **Processes:** without writing code, an analyst adds a user task with a new form and a "send email" step,
   publishes, and new instances follow the new version while running ones finish on the old one.
3. **Safety:** publishing is refused, with readable reasons, for an unknown step, a missing parameter, a free
   expression, a missing form or a gateway variable no form provides.
4. **Adoption:** adding the kit to the example app and switching one hand-coded task takes under a day,
   with no change to that app's security or existing screens.
5. **Compatibility:** the build and tests pass on Spring Boot 3.0.x and 3.5.x with Flowable 7.0 and 7.2, PostgreSQL and H2.
6. **Modularity:**
   - an app with only the forms modules has no Flowable on its classpath;
   - an app with task forms but no modeller works fully;
   - removing a module removes its endpoints, tables and rules without errors in the others.
7. **Import from Flowable 6:**
   - a sample process with `.form` files and one with `formProperty` both convert, with a report listing every field;
   - every converted design passes the design check;
   - the kit makes the same accept/reject decisions as Flowable on generated submissions;
   - on a staging copy of a production installation, every waiting task loads and no past submission is rejected
     (or each difference is explained);
   - the imported processes run unchanged on Flowable 7 with the converted forms.

## 12. Open questions

| Question | Affects |
|---|---|
| Which databases do the target projects use (PostgreSQL, Oracle, SQL Server)? | Migrations (D8) |
| Session login or tokens (JWT/OIDC) in the target projects? | How `@flowkit/client` sends credentials |
| Which project adopts phases 1–2 first? | Real-world test of the adoption criterion |
| Which installations are on Flowable 6, and which form style does each use (`.form` or `formProperty`)? | Scope of phase 2b, choice of the staging pilot |
| Do those processes use start forms (forms on the start event)? | The kit renders task forms today; start forms would need a small addition |
| Can a restored, anonymised copy of production run in staging? Which history level do they use? | Strength of the replay check (criterion 7) |
| Who plans the engine upgrade from 6 to 7 (Spring Boot 2 → 3)? | Prerequisite for applying the import |
| Is there an internal Maven repository and npm registry? | How projects consume the kit after the PoC |
| Who are the designers: managers, analysts, both? Separate rights for publishing? | Roles (section 8) |
| Do forms need languages other than English and Greek? | Translation approach in the components |
| Which first steps belong in the catalogue (email, REST call, update record, assign)? | PoC scope for D4 |
