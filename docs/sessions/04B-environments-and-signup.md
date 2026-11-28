# Session 4B — One flag, three environments (and your first users)

**Previous:** [Session 4A — The whole app, one command](04A-whole-app-in-docker-compose.md)

Two big changes to your own code today:

- **Part 1 — One flag, three switches.** A flag can be on in `dev` and off in `prod` at the same time — the most important idea in the whole design.
- **Part 2 — Signup.** One request creates a user, their organization, and a first project with three environments. Either **all** of that happens, or **none** of it does.

| | Before today | After today |
| --- | --- | --- |
| Turn a flag on | `PUT /flags/{flagId}/state` | `PUT /flags/{flagId}/environments/{environmentId}` |
| What `GET /flags/{flagId}` returns | `…, "enabled": true` | `…, "environments": [ dev, staging, prod ]` |
| Create a project | One row | The project **+ 3 environments** |
| Create a flag | One row | The flag **+ 3 switches, all off** |
| Sign up | — | `POST /auth/signup` — user, organization, project, environments |

**Before you start:**
- Your `api` code should match the end of [session 3B](03B-spring-boot-meets-postgres.md#your-final-structure).
- Postgres is running. In `infra`: `docker compose up -d`.
- **Stop the reference app** from 4A, so your own app can use port 8080: `docker compose stop api`.
- Keep some data from session 3B — at least one organization, project and flag, with one flag turned on. Step 3 moves it to the new tables, and you'll want to watch that happen.
- **Catching up after class?** If you already ran a reference app that includes this session, your database already has V2 and V3. That's fine: copy the migration files **exactly** as written here (so their checksums match), and Steps 9 and 17 will say `up to date` instead of migrating.

---

# Part 1 — One flag, three switches

## Step 1 — The problem

Remember the last homework question from session 2?

> _A customer wants `new-checkout` **on** in their test environment but **off** for real users. What in your current design would have to change?_

Here's the screen our product is supposed to show:

![Flags list](../ui-screens/04-flags-list.png)

**One flag, three switches.** `Live Order Tracking` is on in `dev` and off everywhere else — a feature still being built. Our `flag` table has **one** `enabled` column, so this is impossible today.

An **environment** is one copy of a customer's app: `dev` (where their developers experiment), `staging` (a rehearsal copy), `prod` (the real one their users touch). Every project has all three.

---

## Step 2 — The new design

Think of the screen above as a grid:

```
                       dev      staging    prod
                    ┌────────┬──────────┬────────┐
 new-checkout       │   ON   │    ON    │   ON   │
 live-order-tracking│   ON   │   OFF    │  OFF   │
 holiday-banner     │  OFF   │   OFF    │  OFF   │
                    └────────┴──────────┴────────┘
```

- Each **column** is an environment — a row in a new table, `environment`.
- Each **cell** is one switch — a row in a new table, `flag_environment_state`.
- The `flag` table keeps only what's the same everywhere: its key and name. It **loses** `enabled`.

```
 environment                      flag_environment_state
 ─────────────────────────        ──────────────────────────────
 id               PK      ◄────── environment_id   FK
 organization_id  FK              flag_id          FK ──────► flag(id)
 project_id       FK ──► project  organization_id  FK
 key   dev / staging / prod       id               PK
                                  enabled
```

Two rules, as constraints:
- A project can't have two environments with the same key → `UNIQUE (project_id, key)`.
- A flag can't have two switches in the same environment → `UNIQUE (flag_id, environment_id)`.

And notice **both** new tables carry `organization_id`. Same reason as in session 3A: when we lock things down per company, the check is one `WHERE` away on every table.

---

## Step 3 — A migration that moves real data

So far, migrations only **created** things. This one has to **change** a database that already has data in it — your flags from session 3B, some of them switched on.

Before you change anything, look at what you have. In `infra`:

```bash
docker compose exec postgres psql -U switchly -d switchly
```

```sql
SELECT key, enabled FROM flag;
```

```
         key         | enabled
---------------------+---------
 new-checkout        | t
 live-order-tracking | f
 surge-pricing       | t
(3 rows)
```

Yours will be different. **Remember which flags are on.** Quit psql (`\q`).

In `api/src/main/resources/db/migration/`, create `V2__add_environments.sql`:

```sql
CREATE TABLE environment (
    id               UUID PRIMARY KEY,
    organization_id  UUID NOT NULL REFERENCES organization(id),
    project_id       UUID NOT NULL REFERENCES project(id),
    key              TEXT NOT NULL,
    CONSTRAINT uq_environment_key_per_project UNIQUE (project_id, key)
);

CREATE TABLE flag_environment_state (
    id               UUID PRIMARY KEY,
    organization_id  UUID NOT NULL REFERENCES organization(id),
    flag_id          UUID NOT NULL REFERENCES flag(id),
    environment_id   UUID NOT NULL REFERENCES environment(id),
    enabled          BOOLEAN NOT NULL DEFAULT false,
    CONSTRAINT uq_state_per_flag_and_environment UNIQUE (flag_id, environment_id)
);

-- Every project that already exists gets its three environments.
INSERT INTO environment (id, organization_id, project_id, key)
SELECT gen_random_uuid(), organization_id, id, 'dev' FROM project;

INSERT INTO environment (id, organization_id, project_id, key)
SELECT gen_random_uuid(), organization_id, id, 'staging' FROM project;

INSERT INTO environment (id, organization_id, project_id, key)
SELECT gen_random_uuid(), organization_id, id, 'prod' FROM project;

-- Every flag that already exists gets one switch per environment,
-- set to whatever the flag was before. Nothing changes for anyone.
INSERT INTO flag_environment_state (id, organization_id, flag_id, environment_id, enabled)
SELECT gen_random_uuid(), f.organization_id, f.id, e.id, f.enabled
FROM flag f
JOIN environment e ON e.project_id = f.project_id;

-- The old single switch is no longer needed.
ALTER TABLE flag DROP COLUMN enabled;
```

Read it in four parts:

1. **Two new tables.** Nothing new here.
2. **`INSERT … SELECT`** — "insert one row for every row this `SELECT` finds". `SELECT … 'dev' FROM project` finds every project, so every project gets a `dev` environment. Then `staging`, then `prod`.
3. **Copy every flag's old value into its new switches.** The `JOIN` pairs each flag with the three environments of _its own_ project. A flag that was on is now on in all three; a flag that was off is off in all three.
4. **Drop the old column** — only after its values have been copied.

> **Why copy the old value into _all three_?** Because a migration must never change what users see. If `new-checkout` was on before this migration, the customer's app was showing the new checkout. After the migration, it still must. Turning it off in `dev` or `staging` is the customer's decision, not ours.

Don't run anything yet — the Java code still has `enabled` on `Flag`, so the app wouldn't start. First, the Java side.

---

## Step 4 — Entities

### New: `model/Environment.java`

```java
package live.switchly.api.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "environment")
public class Environment {

    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "organization_id")
    private UUID organizationId;

    @Column(name = "project_id")
    private UUID projectId;

    @Column(name = "key")
    private String key;

    protected Environment() {
        // for JPA
    }

    public Environment(UUID id, UUID organizationId, UUID projectId, String key) {
        this.id = id;
        this.organizationId = organizationId;
        this.projectId = projectId;
        this.key = key;
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public UUID getProjectId() { return projectId; }
    public String getKey() { return key; }
}
```

### New: `model/FlagEnvironmentState.java`

One switch: one flag, in one environment.

```java
package live.switchly.api.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "flag_environment_state")
public class FlagEnvironmentState {

    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "organization_id")
    private UUID organizationId;

    @Column(name = "flag_id")
    private UUID flagId;

    @Column(name = "environment_id")
    private UUID environmentId;

    @Column(name = "enabled")
    private boolean enabled;

    protected FlagEnvironmentState() {
        // for JPA
    }

    public FlagEnvironmentState(UUID id, UUID organizationId, UUID flagId, UUID environmentId, boolean enabled) {
        this.id = id;
        this.organizationId = organizationId;
        this.flagId = flagId;
        this.environmentId = environmentId;
        this.enabled = enabled;
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public UUID getFlagId() { return flagId; }
    public UUID getEnvironmentId() { return environmentId; }
    public boolean isEnabled() { return enabled; }

    public void setEnabled(boolean enabled) { this.enabled = enabled; }
}
```

### Changed: `model/Flag.java`

`enabled` moves out. Replace the whole file:

```java
package live.switchly.api.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "flag")
public class Flag {

    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "organization_id")
    private UUID organizationId;

    @Column(name = "project_id")
    private UUID projectId;

    @Column(name = "key")
    private String key;

    @Column(name = "name")
    private String name;

    protected Flag() {
        // for JPA
    }

    public Flag(UUID id, UUID organizationId, UUID projectId, String key, String name) {
        this.id = id;
        this.organizationId = organizationId;
        this.projectId = projectId;
        this.key = key;
        this.name = name;
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public UUID getProjectId() { return projectId; }
    public String getKey() { return key; }
    public String getName() { return name; }
}
```

The field, the constructor parameter, `isEnabled()` and `setEnabled()` are all gone. Your editor will now show errors in `FlagService` — we rewrite it in Step 7.

---

## Step 5 — Repositories

### New: `repository/EnvironmentRepository.java`

```java
package live.switchly.api.repository;

import live.switchly.api.model.Environment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface EnvironmentRepository extends JpaRepository<Environment, UUID> {

    List<Environment> findByProjectId(UUID projectId);
}
```

### New: `repository/FlagEnvironmentStateRepository.java`

```java
package live.switchly.api.repository;

import live.switchly.api.model.FlagEnvironmentState;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FlagEnvironmentStateRepository extends JpaRepository<FlagEnvironmentState, UUID> {

    List<FlagEnvironmentState> findByFlagId(UUID flagId);

    Optional<FlagEnvironmentState> findByFlagIdAndEnvironmentId(UUID flagId, UUID environmentId);
}
```

`findByFlagIdAndEnvironmentId` → _"WHERE flag_id = ? AND environment_id = ?"_. It returns an `Optional`, because the switch might not exist — for example, if someone sends an environment from a different project.

---

## Step 6 — A new project comes with three environments

Replace `service/ProjectService.java`:

```java
package live.switchly.api.service;

import live.switchly.api.exception.NotFoundException;
import live.switchly.api.model.Environment;
import live.switchly.api.model.Organization;
import live.switchly.api.model.Project;
import live.switchly.api.repository.EnvironmentRepository;
import live.switchly.api.repository.ProjectRepository;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

@Service
public class ProjectService {

    private static final List<String> DEFAULT_ENVIRONMENTS = List.of("dev", "staging", "prod");

    private final OrganizationService organizationService;
    private final ProjectRepository projectRepository;
    private final EnvironmentRepository environmentRepository;

    public ProjectService(OrganizationService organizationService,
                          ProjectRepository projectRepository,
                          EnvironmentRepository environmentRepository) {
        this.organizationService = organizationService;
        this.projectRepository = projectRepository;
        this.environmentRepository = environmentRepository;
    }

    public Project create(UUID organizationId, String name) {
        Organization organization = organizationService.getById(organizationId);  // 404 if it doesn't exist
        Project project = projectRepository.save(new Project(UUID.randomUUID(), organization.getId(), name));

        for (String key : DEFAULT_ENVIRONMENTS) {
            environmentRepository.save(new Environment(UUID.randomUUID(), project.getOrganizationId(), project.getId(), key));
        }
        return project;
    }

    public Project getById(UUID id) {
        return projectRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("Project " + id + " not found"));
    }

    public List<Project> getAllForOrganization(UUID organizationId) {
        organizationService.getById(organizationId);  // 404 if it doesn't exist
        return projectRepository.findByOrganizationId(organizationId);
    }

    public List<Environment> getEnvironments(UUID projectId) {
        getById(projectId);  // 404 if it doesn't exist
        return environmentRepository.findByProjectId(projectId).stream()
                .sorted(Comparator.comparing(environment -> DEFAULT_ENVIRONMENTS.indexOf(environment.getKey())))
                .toList();
    }
}
```

What's new:

- **`DEFAULT_ENVIRONMENTS`** — the three environments every project gets. One list, used in two places.
- **`create`** now saves the project, then loops over the list and saves one environment for each key.
- **`getEnvironments`** returns a project's environments, **sorted dev → staging → prod**. A database never promises any particular order unless you ask for one. `DEFAULT_ENVIRONMENTS.indexOf(key)` gives `dev` 0, `staging` 1, `prod` 2, and we sort by that number.

> **Hold that thought.** Creating a project now writes **four** rows: the project and three environments. What if the app crashes after the second one? You'd have a project with only a `dev` environment. We'll come back to exactly this in Part 2.

---

## Step 7 — What the API returns: your first response DTO

Until now, controllers returned **entities** — `Flag`, `Project` — straight to the client. That worked because each entity looked exactly like what we wanted to send.

Not anymore. A flag's switches now live in **another table**. What the client needs is the flag **plus** its three switches — something no single entity holds. So we describe exactly what we want to send, in a new record.

Create `dto/FlagResponse.java`:

```java
package live.switchly.api.dto;

import java.util.List;
import java.util.UUID;

public record FlagResponse(
        UUID id,
        UUID projectId,
        String key,
        String name,
        List<EnvironmentState> environments
) {

    public record EnvironmentState(UUID environmentId, String environmentKey, boolean enabled) {}
}
```

A **response DTO** is a class whose only job is to be the shape of an answer. It's the mirror image of the request DTOs you've written since session 2.

Notice what's **not** in it: `organizationId`. A DTO lets you choose what leaves the server. In Part 2, that choice will matter a lot more.

---

## Step 8 — `FlagService` and `FlagController`

Replace `service/FlagService.java`:

```java
package live.switchly.api.service;

import live.switchly.api.dto.FlagResponse;
import live.switchly.api.exception.ConflictException;
import live.switchly.api.exception.NotFoundException;
import live.switchly.api.model.Environment;
import live.switchly.api.model.Flag;
import live.switchly.api.model.FlagEnvironmentState;
import live.switchly.api.model.Project;
import live.switchly.api.repository.FlagEnvironmentStateRepository;
import live.switchly.api.repository.FlagRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class FlagService {

    private final ProjectService projectService;
    private final FlagRepository flagRepository;
    private final FlagEnvironmentStateRepository stateRepository;

    public FlagService(ProjectService projectService,
                       FlagRepository flagRepository,
                       FlagEnvironmentStateRepository stateRepository) {
        this.projectService = projectService;
        this.flagRepository = flagRepository;
        this.stateRepository = stateRepository;
    }

    public FlagResponse create(UUID projectId, String key, String name) {
        Project project = projectService.getById(projectId);  // 404 if it doesn't exist

        if (flagRepository.existsByProjectIdAndKey(projectId, key)) {
            throw new ConflictException("A flag with key '" + key + "' already exists in this project");
        }

        Flag flag = flagRepository.save(new Flag(UUID.randomUUID(), project.getOrganizationId(), project.getId(), key, name));

        // One switch per environment, all OFF. A new flag is never accidentally live.
        for (Environment environment : projectService.getEnvironments(projectId)) {
            stateRepository.save(new FlagEnvironmentState(
                    UUID.randomUUID(), flag.getOrganizationId(), flag.getId(), environment.getId(), false));
        }
        return toResponse(flag);
    }

    public FlagResponse getById(UUID id) {
        return toResponse(findFlag(id));
    }

    public List<FlagResponse> getAllForProject(UUID projectId) {
        projectService.getById(projectId);  // 404 if it doesn't exist
        List<FlagResponse> responses = new ArrayList<>();
        for (Flag flag : flagRepository.findByProjectId(projectId)) {
            responses.add(toResponse(flag));
        }
        return responses;
    }

    public FlagResponse setEnabled(UUID flagId, UUID environmentId, boolean enabled) {
        Flag flag = findFlag(flagId);  // 404 if the flag doesn't exist
        FlagEnvironmentState state = stateRepository.findByFlagIdAndEnvironmentId(flagId, environmentId)
                .orElseThrow(() -> new NotFoundException("Environment " + environmentId + " not found for flag " + flagId));

        state.setEnabled(enabled);
        stateRepository.save(state);
        return toResponse(flag);
    }

    private Flag findFlag(UUID id) {
        return flagRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("Flag " + id + " not found"));
    }

    // Builds what the API returns: the flag, plus its switch in every environment (dev, staging, prod).
    private FlagResponse toResponse(Flag flag) {
        List<FlagEnvironmentState> states = stateRepository.findByFlagId(flag.getId());
        List<FlagResponse.EnvironmentState> environments = new ArrayList<>();

        for (Environment environment : projectService.getEnvironments(flag.getProjectId())) {
            for (FlagEnvironmentState state : states) {
                if (state.getEnvironmentId().equals(environment.getId())) {
                    environments.add(new FlagResponse.EnvironmentState(environment.getId(), environment.getKey(), state.isEnabled()));
                }
            }
        }
        return new FlagResponse(flag.getId(), flag.getProjectId(), flag.getKey(), flag.getName(), environments);
    }
}
```

What changed:

| Method | What it does now |
| --- | --- |
| `create` | Saves the flag, then **one switch per environment, all off** — the same promise as our create-flag screen: _"Created off in dev, staging and prod."_ |
| `getById`, `getAllForProject` | Return `FlagResponse` instead of `Flag`. |
| `setEnabled` | Takes an **environment** too. Finds that one switch and flips it. Nothing else changes. |
| `findFlag` (private) | The old `getById`: find a flag or throw 404. Used inside this class. |
| `toResponse` (private) | Builds a `FlagResponse`: for each environment in order, find this flag's switch for it. |

> **Why 404, and not 400, for an environment from another project?** Because the switch `(this flag, that environment)` simply doesn't exist. As far as this flag is concerned, there's no such environment. You'll see this idea again, with real security behind it, next session.

Replace `controller/FlagController.java`:

```java
package live.switchly.api.controller;

import live.switchly.api.dto.CreateFlagRequest;
import live.switchly.api.dto.FlagResponse;
import live.switchly.api.dto.UpdateFlagStateRequest;
import live.switchly.api.service.FlagService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class FlagController {

    private final FlagService flagService;

    public FlagController(FlagService flagService) {
        this.flagService = flagService;
    }

    @PostMapping("/projects/{projectId}/flags")
    @ResponseStatus(HttpStatus.CREATED)
    public FlagResponse create(@PathVariable UUID projectId, @Valid @RequestBody CreateFlagRequest request) {
        return flagService.create(projectId, request.key(), request.name());
    }

    @GetMapping("/projects/{projectId}/flags")
    public List<FlagResponse> getAllForProject(@PathVariable UUID projectId) {
        return flagService.getAllForProject(projectId);
    }

    @GetMapping("/flags/{flagId}")
    public FlagResponse getById(@PathVariable UUID flagId) {
        return flagService.getById(flagId);
    }

    @PutMapping("/flags/{flagId}/environments/{environmentId}")
    public FlagResponse setState(@PathVariable UUID flagId,
                                 @PathVariable UUID environmentId,
                                 @Valid @RequestBody UpdateFlagStateRequest request) {
        return flagService.setEnabled(flagId, environmentId, request.enabled());
    }
}
```

Two changes: every method returns `FlagResponse`, and the switch endpoint now names the environment in its URL. `UpdateFlagStateRequest` (`{"enabled": true}`) is unchanged.

---

## Step 9 — Run it, and watch your data move

Start your app (terminal 1, in `api`):

```bash
./mvnw spring-boot:run
```

Look for:

```
Migrating schema "public" to version "2 - add environments"
Successfully applied 1 migration to schema "public", now at version v2
Started SwitchlyApiApplication in 2.6 seconds
```

Now check the data **moved**. In terminal 2 (in `infra`):

```bash
docker compose exec postgres psql -U switchly -d switchly
```

```sql
SELECT f.key AS flag, e.key AS environment, s.enabled
FROM flag_environment_state s
JOIN flag f        ON f.id = s.flag_id
JOIN environment e ON e.id = s.environment_id
ORDER BY f.key, e.key;
```

```
        flag         | environment | enabled
---------------------+-------------+---------
 live-order-tracking | dev         | f
 live-order-tracking | prod        | f
 live-order-tracking | staging     | f
 new-checkout        | dev         | t
 new-checkout        | prod        | t
 new-checkout        | staging     | t
 surge-pricing       | dev         | t
 surge-pricing       | prod        | t
 surge-pricing       | staging     | t
(9 rows)
```

Every flag that was on is on in all three environments. Every flag that was off is off in all three. And `flag` no longer has an `enabled` column — check with `\d flag`.

### Through the API

Get one of your flags (use your own id — `curl http://localhost:8080/api/v1/projects/PASTE_PROJECT_ID/flags` lists them):

```bash
curl http://localhost:8080/api/v1/flags/PASTE_FLAG_ID
```

```json
{
  "id": "e87e0ce7-…",
  "projectId": "e3e7a82a-…",
  "key": "live-order-tracking",
  "name": "Live Order Tracking",
  "environments": [
    { "environmentId": "d62bd815-…", "environmentKey": "dev",     "enabled": false },
    { "environmentId": "e54d1d62-…", "environmentKey": "staging", "enabled": false },
    { "environmentId": "77b828f1-…", "environmentKey": "prod",    "enabled": false }
  ]
}
```

(Yours comes back on one line. To make JSON readable, add `| python3 -m json.tool` to the end of the `curl` command.)

Copy the `environmentId` of **dev**, and turn the flag on **in dev only**:

```bash
curl -X PUT http://localhost:8080/api/v1/flags/PASTE_FLAG_ID/environments/PASTE_DEV_ENVIRONMENT_ID \
  -H "Content-Type: application/json" -d '{"enabled": true}'
```

In the response: `dev` is `true`, `staging` and `prod` are still `false`. **That's screen 04's "Live Order Tracking" row** — impossible this morning.

Create a new flag:

```bash
curl -X POST http://localhost:8080/api/v1/projects/PASTE_PROJECT_ID/flags \
  -H "Content-Type: application/json" -d '{"key": "holiday-banner", "name": "Holiday Banner"}'
```

Three environments, all `"enabled": false`.

Create a new project, then look at its environments in psql:

```bash
curl -X POST http://localhost:8080/api/v1/orgs/PASTE_ORG_ID/projects \
  -H "Content-Type: application/json" -d '{"name": "Restaurant App"}'
```

```sql
SELECT e.key FROM environment e JOIN project p ON p.id = e.project_id WHERE p.name = 'Restaurant App';
```

Three rows: `dev`, `staging`, `prod`.

### Try to break it

| Try | You get |
| --- | --- |
| Turn on a flag in an environment id that doesn't exist | **404** — `Environment … not found for flag …` |
| Use an environment from a **different** project | **404** — same message. That flag has no switch there. |
| A flag id that doesn't exist | **404** — `Flag … not found` |
| The same flag key twice in a project | **409**, as before |
| The old `PUT /flags/{flagId}/state` | **404** — that endpoint is gone |

**Part 1 is done.** Commit your work before Part 2.

---

# Part 2 — Your first users, and why transactions matter

## Step 10 — What signup has to do

This is our signup screen:

![Sign up](../ui-screens/01-signup.png)

_"One signup creates your company, your first project, and three environments."_ When Riya clicks **Create organization**, the server must:

1. Create a **user** — Riya — with her email and password.
2. Create an **organization** — Zomato.
3. Record that **Riya belongs to Zomato, as its admin**.
4. Create a first **project**…
5. …with its **three environments**.

Five steps. Remember that — Step 18 is about what happens when step 4 fails.

Today we build signup. **Logging in comes next session** — along with tokens, and locking the other endpoints so only signed-in users can use them.

### Two new tables

```
 app_user                          membership                        organization
 ───────────────────────           ────────────────────────          ────────────
 id              PK  ◄──────────── user_id          FK              ┌► id   PK
 email           UNIQUE            organization_id  FK ─────────────┘   name
 password_hash                     role   TENANT_ADMIN / TENANT_DEVELOPER
 name                              id               PK
 platform_owner
```

- **`app_user`**, not `user` — `user` is a reserved word in Postgres; you can't easily name a table that.
- **`membership`** links a user to an organization, with a **role**. Why a separate table, and not just an `organization_id` column on the user? Because one person can belong to more than one company, with a different role in each — an admin at their own startup and a developer at a client. Signup creates exactly one membership: Riya is the `TENANT_ADMIN` of Zomato.
- **`platform_owner`** marks the Switchly team — the people who see every company. Always `false` at signup. It becomes important next session.

---

## Step 11 — The migration

Create `V3__add_users_and_memberships.sql`:

```sql
CREATE TABLE app_user (
    id              UUID PRIMARY KEY,
    email           TEXT NOT NULL,
    password_hash   TEXT NOT NULL,
    name            TEXT NOT NULL,
    platform_owner  BOOLEAN NOT NULL DEFAULT false,
    CONSTRAINT uq_user_email UNIQUE (email)
);

CREATE TABLE membership (
    id               UUID PRIMARY KEY,
    user_id          UUID NOT NULL REFERENCES app_user(id),
    organization_id  UUID NOT NULL REFERENCES organization(id),
    role             TEXT NOT NULL,
    CONSTRAINT uq_membership_user_org UNIQUE (user_id, organization_id)
);
```

Two new tables, nothing to move this time.

---

## Step 12 — Never store a password

Look at the column name: `password_hash`, not `password`. We **never** store what the user typed.

A **hash** is a one-way scramble. Put `correct-horse-battery` in, get out something like `$2a$10$iG41DaU1pio8Ad2hNLaaz.fOptmpl5BJs18CR46/Ovxwwp78dgMVq`. There's no way to turn that back into the password. When Riya logs in next session, we'll hash what she types **again** and compare the two scrambles.

So if someone ever steals our database, they get scrambles, not passwords.

We use **bcrypt**, a hashing method built for passwords. Two things make it right for the job:
- It's **slow on purpose** — about a tenth of a second per guess. Nothing for one login; a disaster for an attacker trying billions of guesses.
- It adds a random **salt** to every hash. Two people with the same password get **different** hashes — you'll see this in Step 17.

Spring has bcrypt ready-made. Add this dependency to `pom.xml`, right after the `postgresql` dependency:

```xml
        <dependency>
            <groupId>org.springframework.security</groupId>
            <artifactId>spring-security-crypto</artifactId>
        </dependency>
```

Reload Maven in your editor (as in session 3B).

> **Only `spring-security-crypto` — not `spring-boot-starter-security`.** The crypto library is just the password-hashing part of Spring Security. The full starter would also switch on Spring Security's login protection, and **every** endpoint would suddenly answer 401. That's next session, done properly.

---

## Step 13 — Entities

### New: `model/Role.java`

```java
package live.switchly.api.model;

public enum Role {
    TENANT_ADMIN,
    TENANT_DEVELOPER
}
```

An `enum` is a type with a fixed list of values. A role can only ever be one of these two — the compiler won't let you type `TENANT_ADMNI` by mistake.

### New: `model/User.java`

```java
package live.switchly.api.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "app_user")
public class User {

    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "email")
    private String email;

    @Column(name = "password_hash")
    private String passwordHash;

    @Column(name = "name")
    private String name;

    @Column(name = "platform_owner")
    private boolean platformOwner;

    protected User() {
        // for JPA
    }

    public User(UUID id, String email, String passwordHash, String name) {
        this.id = id;
        this.email = email;
        this.passwordHash = passwordHash;
        this.name = name;
        this.platformOwner = false;
    }

    public UUID getId() { return id; }
    public String getEmail() { return email; }
    public String getPasswordHash() { return passwordHash; }
    public String getName() { return name; }
    public boolean isPlatformOwner() { return platformOwner; }
}
```

The class is `User`; the table is `app_user`. `@Table` connects them.

### New: `model/Membership.java`

```java
package live.switchly.api.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "membership")
public class Membership {

    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "user_id")
    private UUID userId;

    @Column(name = "organization_id")
    private UUID organizationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "role")
    private Role role;

    protected Membership() {
        // for JPA
    }

    public Membership(UUID id, UUID userId, UUID organizationId, Role role) {
        this.id = id;
        this.userId = userId;
        this.organizationId = organizationId;
        this.role = role;
    }

    public UUID getId() { return id; }
    public UUID getUserId() { return userId; }
    public UUID getOrganizationId() { return organizationId; }
    public Role getRole() { return role; }
}
```

`@Enumerated(EnumType.STRING)` stores the role as its **name** — `'TENANT_ADMIN'` — in the `role` column. (Without it, JPA would store a number, `0` or `1`, which nobody can read in psql.)

---

## Step 14 — Repositories

### New: `repository/UserRepository.java`

```java
package live.switchly.api.repository;

import live.switchly.api.model.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface UserRepository extends JpaRepository<User, UUID> {

    boolean existsByEmail(String email);
}
```

### New: `repository/MembershipRepository.java`

```java
package live.switchly.api.repository;

import live.switchly.api.model.Membership;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface MembershipRepository extends JpaRepository<Membership, UUID> {
}
```

---

## Step 15 — Request and response

### New: `dto/SignupRequest.java`

```java
package live.switchly.api.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record SignupRequest(
        @NotBlank
        @Email
        String email,

        @NotBlank
        @Size(min = 8, message = "must be at least 8 characters")
        String password,

        @NotBlank
        String name,

        @NotBlank
        String organizationName
) {}
```

Two new validation rules: `@Email` (must look like an email address) and `@Size(min = 8)`.

### New: `dto/SignupResponse.java`

```java
package live.switchly.api.dto;

import java.util.UUID;

public record SignupResponse(
        UUID userId,
        String email,
        String name,
        UUID organizationId,
        String organizationName,
        UUID projectId
) {}
```

> **This is why response DTOs matter.** The `User` entity has a `passwordHash` field. If a controller returned a `User` directly, Spring would turn **every field** with a getter into JSON — and send the password hash to whoever asked. `SignupResponse` has no such field, so it can't leak. From now on: **never return an entity that holds anything secret.**

---

## Step 16 — `AuthService` and `AuthController`

### New: `service/AuthService.java`

```java
package live.switchly.api.service;

import live.switchly.api.dto.SignupRequest;
import live.switchly.api.dto.SignupResponse;
import live.switchly.api.exception.ConflictException;
import live.switchly.api.model.Membership;
import live.switchly.api.model.Organization;
import live.switchly.api.model.Project;
import live.switchly.api.model.Role;
import live.switchly.api.model.User;
import live.switchly.api.repository.MembershipRepository;
import live.switchly.api.repository.UserRepository;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final MembershipRepository membershipRepository;
    private final OrganizationService organizationService;
    private final ProjectService projectService;
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public AuthService(UserRepository userRepository,
                       MembershipRepository membershipRepository,
                       OrganizationService organizationService,
                       ProjectService projectService) {
        this.userRepository = userRepository;
        this.membershipRepository = membershipRepository;
        this.organizationService = organizationService;
        this.projectService = projectService;
    }

    public SignupResponse signup(SignupRequest request) {
        String email = request.email().trim().toLowerCase();
        if (userRepository.existsByEmail(email)) {
            throw new ConflictException("An account with email '" + email + "' already exists");
        }

        // 1. The user. We store a hash of the password, never the password itself.
        String passwordHash = passwordEncoder.encode(request.password());
        User user = userRepository.save(new User(UUID.randomUUID(), email, passwordHash, request.name()));

        // 2. Their organization.
        Organization organization = organizationService.create(request.organizationName());

        // 3. The link between them: this user is an admin of this organization.
        membershipRepository.save(new Membership(UUID.randomUUID(), user.getId(), organization.getId(), Role.TENANT_ADMIN));

        // 4. A first project, which also creates dev, staging and prod.
        Project project = projectService.create(organization.getId(), "Default Project");

        return new SignupResponse(user.getId(), user.getEmail(), user.getName(),
                organization.getId(), organization.getName(), project.getId());
    }
}
```

Walk through it:
- **The email is cleaned first** — spaces trimmed, lower-cased — so `Riya@Zomato.com` and `riya@zomato.com` are the same account.
- **`passwordEncoder.encode(...)`** is the bcrypt hash. Only the hash reaches `new User(...)`.
- **Steps 1–4** are the list from Step 10. Notice the service **reuses** `organizationService.create` and `projectService.create` — signup doesn't know how to make an organization or a project, it asks the services that do. And `projectService.create` makes the three environments for free.

It's called `AuthService` because next session, **login** goes in here too.

### New: `controller/AuthController.java`

```java
package live.switchly.api.controller;

import live.switchly.api.dto.SignupRequest;
import live.switchly.api.dto.SignupResponse;
import live.switchly.api.service.AuthService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/signup")
    @ResponseStatus(HttpStatus.CREATED)
    public SignupResponse signup(@Valid @RequestBody SignupRequest request) {
        return authService.signup(request);
    }
}
```

---

## Step 17 — Sign up

Restart your app. The log shows:

```
Migrating schema "public" to version "3 - add users and memberships"
Successfully applied 1 migration to schema "public", now at version v3
```

Sign up:

```bash
curl -i -X POST http://localhost:8080/api/v1/auth/signup \
  -H "Content-Type: application/json" \
  -d '{"email": "riya@zomato.com", "password": "correct-horse-battery", "name": "Riya Sharma", "organizationName": "Zomato Foods"}'
```

```
HTTP/1.1 201
{"userId":"12b2c4d6-…","email":"riya@zomato.com","name":"Riya Sharma","organizationId":"91fa7565-…","organizationName":"Zomato Foods","projectId":"3fbb260d-…"}
```

No password, no hash in the answer. Now look at everything signup made, in psql:

```sql
SELECT email, password_hash, name, platform_owner FROM app_user;
```

```
      email      |                        password_hash                         |    name     | platform_owner
-----------------+--------------------------------------------------------------+-------------+----------------
 riya@zomato.com | $2a$10$iG41DaU1pio8Ad2hNLaaz.fOptmpl5BJs18CR46/Ovxwwp78dgMVq | Riya Sharma | f
(1 row)
```

The password is nowhere in the database.

```sql
SELECT u.email, o.name AS organization, m.role
FROM membership m
JOIN app_user u     ON u.id = m.user_id
JOIN organization o ON o.id = m.organization_id;
```

```
      email      | organization |     role
-----------------+--------------+--------------
 riya@zomato.com | Zomato Foods | TENANT_ADMIN
(1 row)
```

```sql
SELECT p.name AS project, e.key AS environment
FROM environment e
JOIN project p      ON p.id = e.project_id
JOIN organization o ON o.id = p.organization_id
WHERE o.name = 'Zomato Foods';
```

```
     project     | environment
-----------------+-------------
 Default Project | dev
 Default Project | prod
 Default Project | staging
(3 rows)
```

All five things, from one request.

### Same password, different hash

Sign up a second person **with the same password**:

```bash
curl -X POST http://localhost:8080/api/v1/auth/signup \
  -H "Content-Type: application/json" \
  -d '{"email": "nikhil@swiggy.com", "password": "correct-horse-battery", "name": "Nikhil", "organizationName": "Swiggy Instamart"}'
```

```sql
SELECT email, password_hash FROM app_user ORDER BY email;
```

```
       email       |                        password_hash
-------------------+--------------------------------------------------------------
 nikhil@swiggy.com | $2a$10$220r1JjjDKRl45dr1P2/Te14NDZ0fCXbJN2WDIn5t2/DFMjJdGK22
 riya@zomato.com   | $2a$10$iG41DaU1pio8Ad2hNLaaz.fOptmpl5BJs18CR46/Ovxwwp78dgMVq
(2 rows)
```

Same password, completely different hashes — that's the **salt**. Someone reading this table can't even tell that the two passwords are the same.

### Try to break it

The same email again, with different capital letters:

```bash
curl -i -X POST http://localhost:8080/api/v1/auth/signup \
  -H "Content-Type: application/json" \
  -d '{"email": "Riya@Zomato.com", "password": "something-else", "name": "Riya", "organizationName": "Zomato 2"}'
```

```
HTTP/1.1 409
{"error":{"code":"CONFLICT","message":"An account with email 'riya@zomato.com' already exists"}}
```

Bad input:

```bash
curl -i -X POST http://localhost:8080/api/v1/auth/signup \
  -H "Content-Type: application/json" \
  -d '{"email": "not-an-email", "password": "short", "name": "", "organizationName": "X"}'
```

```
HTTP/1.1 400
{"error":{"code":"VALIDATION_FAILED","message":"email: must be a well-formed email address; name: must not be blank; password: must be at least 8 characters"}}
```

(The three problems may come back in a different order.)

---

## Step 18 — Break it: crash in the middle

Signup does five things. What if the server crashes **in the middle**?

Let's make it crash on purpose. In `AuthService.signup`, just **above** the line `// 4. A first project…`, add:

```java
        if (request.organizationName().equals("Crash Test")) {
            throw new IllegalStateException("Simulated crash before the project was created");
        }
```

Restart the app, and sign up Arjun, whose company is named `Crash Test`:

```bash
curl -i -X POST http://localhost:8080/api/v1/auth/signup \
  -H "Content-Type: application/json" \
  -d '{"email": "arjun@crashtest.com", "password": "correct-horse-battery", "name": "Arjun", "organizationName": "Crash Test"}'
```

```
HTTP/1.1 500
{"timestamp":"…","status":500,"error":"Internal Server Error","path":"/api/v1/auth/signup"}
```

The signup failed. But what's in the database?

```sql
SELECT email FROM app_user WHERE email = 'arjun@crashtest.com';
SELECT name FROM organization WHERE name = 'Crash Test';
SELECT COUNT(*) AS projects
FROM project p JOIN organization o ON o.id = p.organization_id
WHERE o.name = 'Crash Test';
```

```
        email
---------------------
 arjun@crashtest.com
(1 row)

    name
------------
 Crash Test
(1 row)

 projects
----------
        0
(1 row)
```

**Steps 1, 2 and 3 happened. Step 4 never did.** Arjun's user exists. His organization exists, with no project. Now Arjun does the natural thing — tries again, with his real company name:

```bash
curl -i -X POST http://localhost:8080/api/v1/auth/signup \
  -H "Content-Type: application/json" \
  -d '{"email": "arjun@crashtest.com", "password": "correct-horse-battery", "name": "Arjun", "organizationName": "Arjun Corp"}'
```

```
HTTP/1.1 409
{"error":{"code":"CONFLICT","message":"An account with email 'arjun@crashtest.com' already exists"}}
```

**Arjun can never sign up again.** His email is taken by a half-built account he can't use. In a real product, that's a support ticket, an engineer deleting rows by hand in production — and a customer who's already annoyed.

Clean it up by hand, the way that engineer would have to:

```sql
DELETE FROM membership WHERE user_id = (SELECT id FROM app_user WHERE email = 'arjun@crashtest.com');
DELETE FROM app_user WHERE email = 'arjun@crashtest.com';
DELETE FROM organization WHERE name = 'Crash Test';
```

---

## Step 19 — `@Transactional`: all or nothing

A **transaction** groups several database changes into one unit: **either all of them happen, or none of them do**. If anything fails in the middle, the database **rolls back** — undoes everything the transaction did, as if it never started.

In Spring, you get one with a single annotation. In `AuthService.java`, add this import:

```java
import org.springframework.transaction.annotation.Transactional;
```

and put `@Transactional` on `signup`:

```java
    @Transactional
    public SignupResponse signup(SignupRequest request) {
```

Leave the crash line in. Restart the app, and sign up Meera, also from `Crash Test`:

```bash
curl -i -X POST http://localhost:8080/api/v1/auth/signup \
  -H "Content-Type: application/json" \
  -d '{"email": "meera@crashtest.com", "password": "correct-horse-battery", "name": "Meera", "organizationName": "Crash Test"}'
```

Still **500** — the code still crashes. But now:

```sql
SELECT COUNT(*) AS users FROM app_user WHERE email = 'meera@crashtest.com';
SELECT COUNT(*) AS organizations FROM organization WHERE name = 'Crash Test';
```

```
 users
-------
     0
(1 row)

 organizations
---------------
             0
(1 row)
```

**Nothing.** The user and the organization were saved — and then rolled back when the crash happened. Meera tries again with her real company:

```bash
curl -i -X POST http://localhost:8080/api/v1/auth/signup \
  -H "Content-Type: application/json" \
  -d '{"email": "meera@crashtest.com", "password": "correct-horse-battery", "name": "Meera", "organizationName": "Meera Labs"}'
```

```
HTTP/1.1 201
```

It works, because the failed attempt left nothing behind.

> **What about `organizationService.create` and `projectService.create`?** They're called **from inside** `signup`, so they join the same transaction. One `@Transactional` at the top covers everything underneath it.

**Now remove the crash line** from `AuthService` — the three lines starting with `if (request.organizationName().equals("Crash Test"))`.

### Two more places that need it

Signup isn't the only method that writes several rows:
- `ProjectService.create` writes a project and three environments.
- `FlagService.create` writes a flag and three switches.

Remember "hold that thought" from Step 6? Same problem, same fix. In **both** files, add the import:

```java
import org.springframework.transaction.annotation.Transactional;
```

and put `@Transactional` on the method:

```java
    @Transactional
    public Project create(UUID organizationId, String name) {
```

```java
    @Transactional
    public FlagResponse create(UUID projectId, String key, String name) {
```

The rule: **if a method writes more than one row, and the rows only make sense together, it needs `@Transactional`.**

Restart, and run a signup and a flag creation once more to check everything still works.

---

## Step 20 — What changed today

| | Files |
| --- | --- |
| **New migrations** | `V2__add_environments.sql`, `V3__add_users_and_memberships.sql` |
| **New entities** | `Environment`, `FlagEnvironmentState`, `User`, `Membership`, and the `Role` enum |
| **New repositories** | `EnvironmentRepository`, `FlagEnvironmentStateRepository`, `UserRepository`, `MembershipRepository` |
| **New DTOs** | `FlagResponse`, `SignupRequest`, `SignupResponse` |
| **New service + controller** | `AuthService`, `AuthController` |
| **Changed** | `Flag` (lost `enabled`), `ProjectService`, `FlagService`, `FlagController`, `pom.xml` |

---

## Your final structure

```
api/src/main/
├── java/live/switchly/api/
│   ├── controller/
│   │   ├── AuthController.java                  ← new
│   │   ├── FlagController.java                  ← changed
│   │   ├── OrganizationController.java
│   │   └── ProjectController.java
│   ├── dto/
│   │   ├── FlagResponse.java                    ← new
│   │   ├── SignupRequest.java                   ← new
│   │   ├── SignupResponse.java                  ← new
│   │   └── … (the request DTOs from before)
│   ├── model/
│   │   ├── Environment.java                     ← new
│   │   ├── Flag.java                            ← changed
│   │   ├── FlagEnvironmentState.java            ← new
│   │   ├── Membership.java                      ← new
│   │   ├── Organization.java
│   │   ├── Project.java
│   │   ├── Role.java                            ← new
│   │   └── User.java                            ← new
│   ├── repository/
│   │   ├── EnvironmentRepository.java           ← new
│   │   ├── FlagEnvironmentStateRepository.java  ← new
│   │   ├── FlagRepository.java
│   │   ├── MembershipRepository.java            ← new
│   │   ├── OrganizationRepository.java
│   │   ├── ProjectRepository.java
│   │   └── UserRepository.java                  ← new
│   └── service/
│       ├── AuthService.java                     ← new
│       ├── FlagService.java                     ← changed
│       ├── OrganizationService.java
│       └── ProjectService.java                  ← changed
└── resources/db/migration/
    ├── V1__create_organization_project_flag.sql
    ├── V2__add_environments.sql                 ← new
    └── V3__add_users_and_memberships.sql        ← new
```

---

## New words

| Word | Meaning |
| --- | --- |
| **Environment** | One copy of a customer's app — `dev`, `staging` or `prod`. Every project has all three. |
| **`INSERT … SELECT`** | Insert one row for every row a `SELECT` finds. How a migration fills a new table from existing data. |
| **Response DTO** | A class whose only job is to be the shape of an answer. Lets you choose exactly what leaves the server. |
| **Hash** | A one-way scramble. You can check a password against it, but never get the password back. |
| **bcrypt** | A hashing method made for passwords: slow on purpose, salted. |
| **Salt** | Random data mixed into each hash, so the same password gives different hashes. |
| **Membership** | The link between a user and an organization, with a role. |
| **Enum** | A type with a fixed list of values, like `Role`. |
| **Transaction** | Several database changes that happen all together, or not at all. |
| **Rollback** | Undoing everything a transaction did, when something inside it fails. |

---

## If something goes wrong

| You see | Fix |
| --- | --- |
| `Schema validation: missing column [enabled] in table [flag]` | V2 dropped `enabled`, but your `Flag.java` still has it. Replace `Flag.java` as in Step 4. |
| `Schema validation: missing table [environment]` | V2 didn't run. Check the file name — `V2__add_environments.sql`, two underscores — and that it's in `db/migration`. |
| `Migration V2__add_environments.sql failed` | A typo in the SQL. Postgres runs each migration as one transaction, so **nothing** from V2 was applied. Fix the SQL and start again. |
| Compile errors in `FlagService` about `setEnabled` or the `Flag` constructor | You changed `Flag.java` but not `FlagService.java` yet. Do Step 8. |
| `package org.springframework.security.crypto... does not exist` | The `spring-security-crypto` dependency is missing, or Maven wasn't reloaded (Step 12). |
| Every request answers **401**, and the log says `Using generated security password` | You added `spring-boot-starter-security` instead of `spring-security-crypto`. Swap it (Step 12). |
| `404 … Environment … not found for flag …` | The environment id belongs to a different project, or you mistyped it. Copy it from `GET /flags/{flagId}` for **that** flag. |
| `404` with `"error":"Not Found"` and a `path` ending in `/state` | That's the old endpoint. Use `PUT /flags/{flagId}/environments/{environmentId}`. |
| Signup always answers **500** | You left the crash line from Step 18 in `AuthService`. Remove it. |
| A new email gets **409** on signup | A crash before `@Transactional` left a half-made user behind. Delete it as in Step 18. |
| `@Transactional` doesn't seem to roll back | Check the import is `org.springframework.transaction.annotation.Transactional`, and that the method is `public`. |

---

## Homework

1. **List a project's environments.** Add `GET /api/v1/projects/{projectId}/environments` to `ProjectController`. The service method already exists — `projectService.getEnvironments(projectId)`. Unknown project → 404.

   <details>
   <summary>Answer</summary>

   In `ProjectController` (add `import live.switchly.api.model.Environment;`):

   ```java
   @GetMapping("/projects/{projectId}/environments")
   public List<Environment> getEnvironments(@PathVariable UUID projectId) {
       return projectService.getEnvironments(projectId);
   }
   ```
   </details>

2. **Screen 04, in SQL.** Write one query that shows every flag of a project as a grid — one row per flag, with `dev`, `staging` and `prod` columns.

   <details>
   <summary>Answer</summary>

   ```sql
   SELECT f.key,
          bool_or(s.enabled) FILTER (WHERE e.key = 'dev')     AS dev,
          bool_or(s.enabled) FILTER (WHERE e.key = 'staging') AS staging,
          bool_or(s.enabled) FILTER (WHERE e.key = 'prod')    AS prod
   FROM flag f
   JOIN flag_environment_state s ON s.flag_id = f.id
   JOIN environment e            ON e.id = s.environment_id
   GROUP BY f.key
   ORDER BY f.key;
   ```

   `FILTER (WHERE …)` makes each column look only at one environment's row. Each flag has exactly one switch per environment, so `bool_or` just picks that one value.
   </details>

3. **Read a hash.** Every hash in `app_user` starts with `$2a$10$`. What do you think `2a` and `10` mean? Try signing up someone with a 60-character password — is the hash longer?

   <details>
   <summary>Answer</summary>

   `2a` is the bcrypt **version**. `10` is the **cost**: bcrypt does 2¹⁰ = 1,024 rounds of work. Raising it to 11 doubles the time — for us, and for an attacker. And no, the hash is always 60 characters, whatever the password's length.
   </details>

---

## Checkpoint

- ✅ The log shows V2 and V3 applied, and your old flags kept their on/off values in all three environments.
- ✅ You can turn a flag on in `dev` only, and `staging` and `prod` stay off.
- ✅ A new project gets `dev`, `staging` and `prod`; a new flag gets three switches, all off.
- ✅ `POST /auth/signup` creates a user, an organization, a membership, a project and three environments — and the password is stored only as a bcrypt hash.
- ✅ You saw a half-finished signup lock someone out, and `@Transactional` fix it.
- ✅ You can explain why `SignupResponse` exists, instead of returning the `User` entity.

**Next session:** Riya can sign up — but she can't **log in** yet, and anyone can still call every endpoint. Next time: login, tokens, and making sure Zomato can never see Swiggy's flags.
