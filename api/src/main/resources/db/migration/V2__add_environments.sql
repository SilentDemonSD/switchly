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