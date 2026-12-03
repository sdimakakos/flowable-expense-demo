# Flowable Expense Approval Demo

Spring Boot 3 + Flowable 7.2 (embedded engine) + H2 in-memory DB (default) or PostgreSQL (`postgres` profile). Java 25 (LTS), Maven.

## Architecture

![Architecture: clients call controllers through Spring Security; services use the embedded Flowable engine and share one database with it](docs/architecture.svg)

The teal numbers follow one expense over 100 from submission to decision:

1. An employee submits the expense from the Web UI (`POST /expenses`). The employee name comes from the login.
2. `ExpenseService` inserts the `expense` row and starts `expenseApproval` **in one transaction**.
3. The gateway sends amounts over 100 to the managers' "Review expense" task. On `TASK_CREATED`,
   `FormVersionPinning` stores the current form version on the task.
4. A manager opens the task form: `TaskFormService` returns the pinned Form.io design and the current values.
5. On submit, the server checks the values against the same design, stores them as process variables and completes the task.
6. The gateway reads `${approved}`; the notify step calls `ExpenseActions`, which updates the expense status.

Separately, the Form builder saves new design versions to `form_definition` (`expense-review.json` is the built-in
version 0). The BPMN file is deployed at startup; the Process modeller (bpmn-js) publishes newer versions of it
after the server has checked them (`ProcessModelService`, see "Design the process visually").
The diagram is `docs/architecture.svg`; edit it by hand when the architecture changes.

## The process

```
Expense submitted -> amount <= 100? --yes--> Auto-approve -----------------> Notify: approved -> end
                                    --no---> Review expense (managers) -> approved? --yes--> Notify: approved -> end
                                                                                    --no---> Notify: rejected -> end
```

- BPMN: `src/main/resources/processes/expense-approval.bpmn20.xml` (auto-deployed on startup)
- Service task code: `ExpenseActions.java`
- REST API: `ExpenseController.java`
- Web UI: a React app with hooks in `frontend/` (Vite), served by the app at http://localhost:8080, see "Web UI (React)"
- Task forms: Form.io designs, drawn by the browser and checked by the server; designer at
  http://localhost:8080/form-builder (`frontend/src/pages/FormBuilderPage.jsx`), see "Task forms (Form.io)"
- Process modeller: bpmn-js at http://localhost:8080/process-modeller (`frontend/src/pages/ProcessModellerPage.jsx`),
  see "Design the process visually"
- Security: `SecurityConfig.java`, users and roles in the database (see below)
- Expense records: the `expense` table (see below), via `ExpenseService` / `ExpenseRepository`

## Where the data lives

| Data | Stored in | Managed by |
|---|---|---|
| The expense itself: employee, type, amount, description, status, who decided and when | `expense` table | Flyway (`V3__create_expense_table.sql`), `ExpenseRepository` (plain SQL via `JdbcClient`) |
| Users and roles | `app_user`, `app_role`, `app_user_role` | Flyway (`V1`, `V2`), Spring Security |
| The process: where each expense is in the flow, open tasks, audit history | `act_*` tables | Flowable |
| Form.io form designs, every saved version (the only description of a task form) | `form_definition` table | Flyway (`V4__create_form_definition_table.sql`), `FormDefinitionRepository` |
| Which design version a waiting task uses | task variable `formVersion` (`act_ru_variable`) | `FormVersionPinning` |
| Process drafts from the modeller, and who published which version | `process_model`, `process_publication` tables | Flyway (`V5__create_process_model_tables.sql`), `ProcessModelRepository` |
| Published process versions (the BPMN the engine runs) | `act_re_deployment`, `act_re_procdef`, `act_ge_bytearray` | Flowable |

The process only carries what it needs: `expenseId` (link to the row), `amount` (read by the
`${amount <= 100}` gateway), `employee` and `expenseType` (for logs and possible routing by type).
`ExpenseService.submit` inserts the row and starts the process **in one transaction**, and the
`notify` step updates the row's status in Flowable's transaction, so the two never disagree.

### Expense types

`ExpenseType.java` (enum): `TRAVEL`, `MEALS`, `ACCOMMODATION`, `EQUIPMENT`, `OTHER`.
The database and API use only these codes (`expense_type` column, guarded by a `CHECK` constraint);
**labels and translations live in the React app** (`translations` in `frontend/src/i18n.jsx`, English and Greek).

To add a type:
1. Add the constant to `ExpenseType.java` (never rename or remove one that rows use).
2. Add a migration that replaces the constraint, e.g. `V4__add_expense_type_training.sql`:
   ```sql
   alter table expense drop constraint ck_expense_type;
   alter table expense add constraint ck_expense_type
       check (expense_type in ('TRAVEL', 'MEALS', 'ACCOMMODATION', 'EQUIPMENT', 'OTHER', 'TRAINING'));
   ```
3. Add its label to every language in `frontend/src/i18n.jsx` (a missing label shows the code).
4. Add it to the `expenseType` select in the review form (`src/main/resources/forms/expense-review.json`,
   or in the builder) and its Greek label under `formio` in `frontend/src/i18n.jsx`.

## Users, roles and login (Spring Security)

Everything requires a login. Users and roles live in the app's own tables, created by Flyway
from `src/main/resources/db/migration` (Flowable's `act_*` tables are separate and managed by Flowable):

| Table | Contents |
|---|---|
| `app_user` | `username`, `password` (BCrypt, stored as `{bcrypt}...`), `enabled` |
| `app_role` | `EMPLOYEE`, `MANAGER` |
| `app_user_role` | which user has which roles (many-to-many) |
| `flyway_schema_history` | which migrations have run (Flyway's own bookkeeping) |

Demo users seeded by `V2__seed_demo_users.sql`. **Local demo only: every password is `demo`.**

| User | Roles | Can |
|---|---|---|
| `anna`, `nikos` | EMPLOYEE | submit expenses, see their own |
| `maria` | EMPLOYEE, MANAGER | also see all expenses and approve/reject |

The `MANAGER` role is what grants access to the BPMN's `managers` candidate group tasks.
The submitting employee is taken from the login, and the approving manager is recorded as the task assignee.

- Browser: you're sent to Spring's login page at `/login`; "Log out" is on the page.
- Scripts: send the username and password with each request (HTTP Basic), see "Try it" below.
- To add a user, hash the password with BCrypt and add a new migration (e.g. `V4__add_users.sql`, using the next free version number);
  never edit a migration that has already run.

## REST API

| Method | Path | Purpose | Who |
|---|---|---|---|
| GET | `/me` | The logged-in user and roles | anyone logged in |
| GET | `/expense-types` | Type codes for the form | anyone logged in |
| POST | `/expenses` | Submit an expense for yourself (`{"expenseType": "MEALS", "amount": 50, "description": "Taxi"}`) | EMPLOYEE |
| GET | `/expenses` | Expenses from the `expense` table | own; MANAGER sees all |
| GET | `/expenses/{id}` | One expense (by expense id) | owner or MANAGER |
| GET | `/tasks?group=managers` | Open tasks for a group, each with its expense | MANAGER |
| POST | `/tasks/{taskId}/complete` | Approve or reject (`{"approved": true}`, `{"approved": false, "comment": "..."}`), checked by the task's form | MANAGER |
| GET | `/tasks/{taskId}/form` | The task's form: Form.io design, current values, editable keys (see "Task forms") | MANAGER |
| POST | `/tasks/{taskId}/form` | Submit the form; completes the task (`{"approved": false, "comment": "Too high"}`); 400 with `errors` if a check fails | MANAGER |
| GET | `/forms` | Form keys the builder can open (built-in, saved, used in the BPMN) | anyone logged in |
| GET | `/forms/{key}[?version=n]` | A Form.io design: `{formKey, version, schema}`, latest by default (0 = built-in) | anyone logged in |
| GET | `/forms/{key}/requirements` | What the BPMN needs from that design (variables its gateway reads, server-owned variables) | anyone logged in |
| PUT | `/forms/{key}` | Save a Form.io schema as a new version; returns `{formKey, version, warnings}`, or 400 with `errors` | MANAGER |
| GET | `/models` | Deployed processes and modeller drafts | MANAGER |
| GET | `/models/palette` | What the modeller may use: actions, groups, forms, variables | MANAGER |
| GET | `/models/{key}` | BPMN XML: the draft if there is one, else the latest deployed version | MANAGER |
| PUT | `/models/{key}` | Save BPMN XML (body, `application/xml`) as the draft; returns `{key, problems}` | MANAGER |
| DELETE | `/models/{key}/draft` | Discard the draft | MANAGER |
| POST | `/models/{key}/validate` | Check BPMN XML (body) without saving; returns `{problems}` | MANAGER |
| POST | `/models/{key}/publish` | Check and deploy as a new process version; 400 with `problems` if refused | MANAGER |
| GET | `/models/{key}/publications` | Who published which version when | MANAGER |

## Run

### Shortcuts: `run.ps1` (like `npm run`)

```powershell
.\run.ps1          # list the commands
.\run.ps1 dev      # app on in-memory H2
.\run.ps1 start    # PostgreSQL in Docker + app on it
.\run.ps1 test     # tests; extra args go to Maven, e.g. .\run.ps1 test -Dtest=TaskFormTest
.\run.ps1 ui       # React UI with hot reload on http://localhost:5173 (run dev or start too)
.\run.ps1 stop     # stop the containers, keep the data   (reset: delete the data, asks first)
```

It finds an installed JDK matching `<java.version>` in `pom.xml` and uses it for that run only,
so the JDK on your PATH can stay as it is. If execution policy blocks it:
`powershell -ExecutionPolicy Bypass -File .\run.ps1 dev`.

The plain Maven and Docker commands below do the same, with `JAVA_HOME` pointing at the right JDK.

### Plain commands

```bash
mvn spring-boot:run      # or: mvn test  (process, security, expense table and transaction tests)
```

By default the app uses an in-memory H2 database: all data is lost on restart.

The first build downloads Node.js into `frontend/node` and the UI's packages into `frontend/node_modules`
(about a minute); later builds reuse them. No Node.js installation is needed.

### Run on PostgreSQL (data survives restarts)

Needs Docker. `docker-compose.yml` starts PostgreSQL 16 with a persistent volume;
`application-postgres.properties` points the app at it. Flowable creates its tables on first start.

```powershell
docker compose up -d                                   # start PostgreSQL
mvn spring-boot:run "-Dspring-boot.run.profiles=postgres"
```

```powershell
docker compose down      # stop PostgreSQL, keep data
docker compose down -v   # stop and delete all data
```

Tests (`mvn test`) always use H2, so they don't need Docker.

## Web UI (React)

One React app (function components and hooks) in `frontend/`, built with [Vite](https://vite.dev).
Maven builds it (`frontend-maven-plugin` in `pom.xml`, with its own Node.js) into `frontend/dist` and copies that
into the jar's `static/` folder, so `mvn spring-boot:run`, `mvn package` and `run.ps1` work as before.

| Page | Address | Who | File (in `frontend/`) |
|---|---|---|---|
| Expenses: submit, manager tasks with their Form.io forms, the list | `/` | everyone | `src/pages/ExpensesPage.jsx` |
| Form builder (Form.io) | `/form-builder` | managers | `src/pages/FormBuilderPage.jsx` |
| Process modeller (bpmn-js) | `/process-modeller` | managers | `src/pages/ProcessModellerPage.jsx`, `src/modeller/` |

- **Side menu** (`src/SideNav.jsx`): the pages, the language, who is signed in, Log out, and a pin that keeps it open.
  Managers see the two design pages; the server refuses those pages and their APIs to anyone else anyway.
- **Switching pages** happens in the browser (React Router). Opening an address directly or reloading works too:
  `UiController` returns the app for `/form-builder` and `/process-modeller`. The old `builder.html` and
  `modeler.html` addresses redirect to them.
- **Shared code**: `src/api.js` (calls with the CSRF token; back to the login page when the session ends),
  `src/i18n.jsx` (translations and the language choice), `src/session.jsx` (the signed-in user from `GET /me`),
  `src/useStoredState.js` (settings remembered in the browser: language, pinned menu).
- **Libraries** come from npm (`frontend/package.json`), not CDNs: React, React Router, Bootstrap 4 and Font Awesome 4
  (Form.io draws with them), Form.io, bpmn-js. The two design pages are loaded only when opened.
- **Working on the UI**: `.\run.ps1 ui` starts Vite on http://localhost:5173 with hot reload. It sends API calls to the
  app on port 8080, so run `.\run.ps1 dev` (or `start`) as well, and sign in at http://localhost:5173/login.
- **Skip the UI build** when only Java changed: `mvn test "-Dskip.npm" "-Dskip.installnodenpm"`
  (the app then serves the last `frontend/dist`).
- **VS Code / Eclipse**: `pom.xml` tells their Maven support (m2e) to skip the UI build. After changing `pom.xml`,
  accept the "update project configuration" prompt; until then the IDE may run `npm ci`, which empties
  `frontend/node_modules` in the middle of other builds.

## Design the process visually (Process modeller, bpmn.io)

Sign in as **maria** (manager) and open **Process modeller** in the side menu (http://localhost:8080/process-modeller).
It is [bpmn-js](https://bpmn.io) inside the app: same login, same roles, no extra container.
It opens `expenseApproval` from the engine; the BPMN file carries a diagram (`bpmndi`) for that.

What a manager can do, and what keeps it safe:

| In the modeller | What the server allows (`ProcessModelValidator`) |
|---|---|
| Start/end events, tasks, exclusive and parallel gateways, flows | Only these; no scripts, listeners, timers, sub-processes, multi-instance |
| **User task**: pick a group and a Form.io form from lists | The group is in the catalogue; the form has a design; no fixed assignee |
| **Service task**: pick an action from a list | The expression is exactly one catalogue action (`ProcessModelCatalog`); no Java class or free expression |
| **Condition** on a flow: variable, operator, value (or as text) | Only variables, numbers, `'text'`, comparisons, and/or/not; no method calls, so no beans and no `execution` |
| | Every variable a condition reads is set by the start, an action or a form field |
| Gateway: pick a flow and **Make default** | A gateway with several ways out has a default flow (no instance can get stuck), and every step is connected |
| | A variable read right after a user task is a required, editable field of its form (the form builder checks the same from its side) |
| | Flowable's own validator finds nothing the engine would refuse |

- **Save draft** stores the XML in `process_model` (incomplete models are fine) and lists the problems.
- **Validate** checks without saving; problems are listed and outlined in red, click one to select the element.
- **Publish** checks again and deploys it as a **new version** of the process (`process_publication` keeps who and when).
  New expenses use it; expenses already in progress finish on the version they started with.
- **Download BPMN** gives the XML, e.g. to replace `src/main/resources/processes/expense-approval.bpmn20.xml`.

Notes:
- The catalogue is code: a new kind of step means a new method on `ExpenseActions` and an entry in `ProcessModelCatalog`.
- The demo only starts `expenseApproval` (on submit). Other keys can be published, but nothing starts them yet.
- On PostgreSQL, a changed BPMN file in the project is deployed again at startup and becomes the latest version,
  above what was published from the modeller. Publish from the modeller again, or put the downloaded XML in the project.

## Try it (PowerShell)

```powershell
# Demo logins (HTTP Basic). Local demo users only.
function New-DemoLogin($user) { @{ Authorization = 'Basic ' + [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes("${user}:demo")) } }
$anna = New-DemoLogin anna; $nikos = New-DemoLogin nikos; $maria = New-DemoLogin maria

# 1. Small expense -> auto-approved, process ends immediately
Invoke-RestMethod -Method Post http://localhost:8080/expenses -Headers $anna -ContentType 'application/json' `
  -Body '{"expenseType":"TRAVEL","amount":50,"description":"Taxi"}'

# 2. Large expense -> waits for a manager
$p = Invoke-RestMethod -Method Post http://localhost:8080/expenses -Headers $nikos -ContentType 'application/json' `
  -Body '{"expenseType":"ACCOMMODATION","amount":850,"description":"Conference hotel"}'

# 3. See the manager's open tasks (as maria; anna or nikos would get 403)
$t = Invoke-RestMethod http://localhost:8080/tasks?group=managers -Headers $maria
$t

# 4. Approve (to reject, a reason is required: '{"approved":false,"comment":"Too expensive"}')
Invoke-RestMethod -Method Post "http://localhost:8080/tasks/$($t[0].taskId)/complete" -Headers $maria `
  -ContentType 'application/json' -Body '{"approved":true}'

# 5. Check the result (as the employee)
Invoke-RestMethod "http://localhost:8080/expenses/$($p.id)" -Headers $nikos

# 6. List expenses: nikos sees his own, maria sees all
Invoke-RestMethod http://localhost:8080/expenses -Headers $nikos
Invoke-RestMethod http://localhost:8080/expenses -Headers $maria
```

Watch the console for the `>>> Expense ... was APPROVED/REJECTED` log line.

## Task forms (Form.io)

The "Review expense" task's form is described in **one place: its Form.io design**. The BPMN only names it:

```xml
<userTask id="managerReview" name="Review expense" flowable:candidateGroups="managers"
          flowable:formKey="expense-review"/>
```

[Form.io](https://github.com/formio/formio.js) (open source, MIT) draws the form in the browser and gives managers a
drag-and-drop builder. The server reads **the same design** to check every submission, so fields, types,
required, read-only and rules are written once:

| In the Form.io design | Browser (Form.io) | Server (`FormIoForm`, `TaskFormService`) |
|---|---|---|
| Field **Property Name** (API tab) | field key | process variable name |
| Field type, Radio/Select **Data Type** | widget | value type: text, number, whole number (`decimalLimit` 0), `true`/`false` |
| **Required**, Min/Max length, Min/Max, Regular expression | checked before submit | checked again on submit |
| **Disabled** | shown, not editable | read-only: never accepted from a submission |
| Radio / Select values | the choices | the value must be one of them |
| **JSONLogic** rule (Validation tab) | run by Form.io | run by `JsonLogic.java`, e.g. "a reason is needed when rejecting" |

How it fits together:

```
Form builder (Form.io)        --PUT /forms/expense-review--> form_definition table (v1, v2, ...)
                                  refused if the server couldn't enforce the design
task created  --> FormVersionPinning stores the current version on the task (task variable "formVersion")
Expenses "Open form":   GET /tasks/{id}/form  -> the task's design + current values + editable keys
                                                 --> Form.io renders it, pre-filled
                        submit                -> POST /tasks/{id}/form with the editable values
                                                 -> server checks them against the same design,
                                                    stores them as process variables, completes the task
```

- **What the server supports**: Text field, Text area, Email, Phone, URL, Date/Time (stored as text), Number,
  Currency, Checkbox, Radio and Select (values listed in the form); layout components (panels, columns, tables, tabs);
  the validation settings above; JSONLogic operators `var if and or ! !! == != === !== < <= > >= in`.
- **Saving is refused** (400 with the reasons, shown in the builder) when the server couldn't enforce the design the
  way the browser does: custom JavaScript (validation, conditions, calculated values), conditional show/hide,
  multiple values, other field types, other JSONLogic operators. Nothing is ever checked only halfway.
- **The one link to the BPMN**: the gateway after the task reads `${approved}`, so a design must have a
  required, editable `approved` field. The builder finds these variables in the conditions right after the task
  (`GET /forms/{key}/requirements`) and refuses a design without them.
- **Server-owned variables** (`expenseId`, `employee`, `amount`, `expenseType`, `decidedBy`, `outcome`): a design may
  show them only as Disabled, and submissions can't set them (`TaskFormService.SERVER_OWNED`). The server sets
  `decidedBy` from the login.
- **Versions**: each save creates a new version. A task keeps the version that was current when it was created,
  so a new design never changes the rules for a task already waiting; new tasks get the new version.
  Older versions stay in the table: to go back, `PUT` an older schema again (e.g. the `schema` from
  `GET /forms/expense-review?version=0`, the built-in one) so it becomes the newest version.
- **Built-in default**: `src/main/resources/forms/expense-review.json`, used until a version is saved.
- **Quick Approve** on the main page uses `POST /tasks/{id}/complete`, which goes through the same design.
  Rejecting needs a reason, so it's done in the form.
- **Languages**: the Form.io labels are English in the design and translated in `frontend/src/i18n.jsx` (`translations.el.formio`).
  A label you add in the builder shows in English until you add its translation there.
- Tests: `FormIoFormTest` (reading designs, checks, JSONLogic), `TaskFormTest` (submits, pinning),
  `FormDefinitionTest` (saving, refused designs, requirements).

Flowable 7 Open Source has no form engine of its own (`.form` files ended with 6.8.1; the built-in alternative,
`flowable:formProperty`, would describe the fields a second time in the BPMN). See
[docs/flowable-form-engines-matrix.md](docs/flowable-form-engines-matrix.md).

Try it in the browser: log in as `maria`, submit an expense over 100, click **Open form**, choose Reject without a
comment (the form stops you), add one and complete. Then open **Form builder**, add e.g. a Text field "Cost center"
and save: new tasks show it, and its value is stored as the process variable `costCenter`. No BPMN change, no restart.

Or with PowerShell, using the logins from "Try it":

```powershell
$p = Invoke-RestMethod -Method Post http://localhost:8080/expenses -Headers $nikos -ContentType 'application/json' `
  -Body '{"expenseType":"ACCOMMODATION","amount":850,"description":"Conference hotel"}'
$t = (Invoke-RestMethod http://localhost:8080/tasks?group=managers -Headers $maria) | Where-Object { $_.expense.id -eq $p.id }
$f = Invoke-RestMethod "http://localhost:8080/tasks/$($t.taskId)/form" -Headers $maria
$f.data; $f.editable                                   # current values; what may be sent
Invoke-RestMethod -Method Post "http://localhost:8080/tasks/$($t.taskId)/form" -Headers $maria `
  -ContentType 'application/json' -Body '{"approved":false,"comment":"Over the hotel limit"}'
```

## Key Flowable concepts in this demo

| Concept | Where |
|---|---|
| `RuntimeService.startProcessInstanceByKey` | starts a process with variables |
| Exclusive gateway + `${amount <= 100}`, default flow to the managers | routing on variables; the default is taken when no condition is true |
| Service task with `flowable:expression` | calls a Spring bean |
| User task with `candidateGroups` | waits for a human; queried via `TaskService` |
| `HistoryService` | inspect finished processes |
| `flowable:formKey` | names the task's Form.io design; Flowable stores it, the app interprets it |
| `TaskService.complete(taskId, variables)` | completes a task with the form's checked values as process variables |
| Event listener on `TASK_CREATED` | `FormVersionPinning`: pins the form version on each new task |

## Next steps to explore

- Add a step to the catalogue (a new `ExpenseActions` method) and use it from the Process modeller.
- Add `flowable-spring-boot-starter-process-rest` to get Flowable's full REST API.
