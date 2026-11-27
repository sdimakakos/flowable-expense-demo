# Flowable Expense Approval Demo

Spring Boot 3 + Flowable 7 (embedded engine) + H2 in-memory DB (default) or PostgreSQL (`postgres` profile). Java 21, Maven.

## The process

```
Expense submitted -> amount <= 100? --yes--> Auto-approve -----------------> Notify: approved -> end
                                    --no---> Review expense (managers) -> approved? --yes--> Notify: approved -> end
                                                                                    --no---> Notify: rejected -> end
```

- BPMN: `src/main/resources/processes/expense-approval.bpmn20.xml` (auto-deployed on startup)
- Service task code: `ExpenseActions.java`
- REST API: `ExpenseController.java`
- Web UI: `src/main/resources/static/index.html` (React from a CDN, no build step) at http://localhost:8080
- Security: `SecurityConfig.java`, users and roles in the database (see below)
- Expense records: the `expense` table (see below), via `ExpenseService` / `ExpenseRepository`

## Where the data lives

| Data | Stored in | Managed by |
|---|---|---|
| The expense itself: employee, type, amount, description, status, who decided and when | `expense` table | Flyway (`V3__create_expense_table.sql`), `ExpenseRepository` (plain SQL via `JdbcClient`) |
| Users and roles | `app_user`, `app_role`, `app_user_role` | Flyway (`V1`, `V2`), Spring Security |
| The process: where each expense is in the flow, open tasks, audit history | `act_*` tables | Flowable |

The process only carries what it needs: `expenseId` (link to the row), `amount` (read by the
`${amount > 100}` gateway), `employee` and `expenseType` (for logs and possible routing by type).
`ExpenseService.submit` inserts the row and starts the process **in one transaction**, and the
`notify` step updates the row's status in Flowable's transaction, so the two never disagree.

### Expense types

`ExpenseType.java` (enum): `TRAVEL`, `MEALS`, `ACCOMMODATION`, `EQUIPMENT`, `OTHER`.
The database and API use only these codes (`expense_type` column, guarded by a `CHECK` constraint);
**labels and translations live in the React app** (`translations` in `index.html`, English and Greek).

To add a type:
1. Add the constant to `ExpenseType.java` (never rename or remove one that rows use).
2. Add a migration that replaces the constraint, e.g. `V4__add_expense_type_training.sql`:
   ```sql
   alter table expense drop constraint ck_expense_type;
   alter table expense add constraint ck_expense_type
       check (expense_type in ('TRAVEL', 'MEALS', 'ACCOMMODATION', 'EQUIPMENT', 'OTHER', 'TRAINING'));
   ```
3. Add its label to every language in `index.html` (a missing label shows the code).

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
| POST | `/tasks/{taskId}/complete` | Approve or reject (`{"approved": true/false}`) | MANAGER |

## Run

```bash
mvn spring-boot:run      # or: mvn test  (process, security, expense table and transaction tests)
```

By default the app uses an in-memory H2 database: all data is lost on restart.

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

## Design the process visually (Flowable Modeler)

`docker-compose.yml` includes the **Flowable UI 6.8.0 Modeler** under the `designer` profile.
It is the last open-source Flowable designer (archived, unmaintained): fine locally, never expose it.
It stores models in its own `flowable_ui` database, separate from the app's `flowable` database.

```powershell
docker compose --profile designer up -d     # PostgreSQL + Modeler (first start ~1 min)
```

Open http://localhost:8081/flowable-ui/modeler and sign in with **admin / test** (local demo account).

The workflow: the BPMN file in this project is the source of truth; the Modeler is just an editor.

```powershell
.\scripts\designer.ps1 import    # first time: load the project's BPMN into the Modeler
# ...edit and save the "Expense Approval" model in the browser...
.\scripts\designer.ps1 export    # write it back to src/main/resources/processes/expense-approval.bpmn20.xml
mvn test                         # check the changed process still behaves
```

Restart the app to deploy the change. Flowable creates a **new version** of `expenseApproval`:
new expenses use it, expenses already in progress finish on the version they started with.

Notes:
- The Modeler only edits the diagram. Java code it refers to (e.g. `${expenseActions.notify(...)}`)
  must exist in `ExpenseActions.java`; a typo only shows up when that step runs. `mvn test` catches it for the tested paths.
- Don't use the Modeler's "Publish"/app deployment: that deploys to the Modeler's own engine, not to this app.
- If the script is blocked by execution policy: `powershell -ExecutionPolicy Bypass -File .\scripts\designer.ps1 export`.
- Stop it with `docker compose --profile designer down`. `docker compose down -v` also deletes the Modeler's models.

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

# 4. Approve (or set false to reject)
Invoke-RestMethod -Method Post "http://localhost:8080/tasks/$($t[0].taskId)/complete" -Headers $maria `
  -ContentType 'application/json' -Body '{"approved":true}'

# 5. Check the result (as the employee)
Invoke-RestMethod "http://localhost:8080/expenses/$($p.id)" -Headers $nikos

# 6. List expenses: nikos sees his own, maria sees all
Invoke-RestMethod http://localhost:8080/expenses -Headers $nikos
Invoke-RestMethod http://localhost:8080/expenses -Headers $maria
```

Watch the console for the `>>> Expense ... was APPROVED/REJECTED` log line.

## Key Flowable concepts in this demo

| Concept | Where |
|---|---|
| `RuntimeService.startProcessInstanceByKey` | starts a process with variables |
| Exclusive gateway + `${amount > 100}` | routing on variables |
| Service task with `flowable:expression` | calls a Spring bean |
| User task with `candidateGroups` | waits for a human; queried via `TaskService` |
| `HistoryService` | inspect finished processes |

## Next steps to explore

- Open the BPMN file in the Flowable Modeler or the Flowable VS Code / Eclipse plugin to see it as a diagram.
- Add `flowable-spring-boot-starter-process-rest` to get Flowable's full REST API.
