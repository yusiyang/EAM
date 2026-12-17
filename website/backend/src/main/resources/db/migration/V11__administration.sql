CREATE TABLE eam_admin_entry (
    org_id VARCHAR(36) NOT NULL REFERENCES eam_org_scope(org_id),
    kind VARCHAR(24) NOT NULL,
    id VARCHAR(36) NOT NULL,
    revision INTEGER NOT NULL,
    content_json TEXT NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (org_id, kind, id)
);
CREATE TABLE eam_admin_schedule (
    org_id VARCHAR(36) NOT NULL REFERENCES eam_org_scope(org_id),
    task VARCHAR(32) NOT NULL,
    enabled BOOLEAN NOT NULL,
    minutes INTEGER NOT NULL CHECK (minutes BETWEEN 15 AND 525600),
    next_run TIMESTAMP WITH TIME ZONE NOT NULL,
    owner_id VARCHAR(36) NOT NULL,
    PRIMARY KEY (org_id, task)
);
CREATE INDEX eam_admin_due ON eam_admin_schedule(enabled, next_run);
CREATE TABLE eam_admin_run (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL REFERENCES eam_org_scope(org_id),
    task VARCHAR(32) NOT NULL,
    started_at TIMESTAMP WITH TIME ZONE NOT NULL,
    finished_at TIMESTAMP WITH TIME ZONE,
    result VARCHAR(16) NOT NULL,
    summary TEXT NOT NULL,
    artifact VARCHAR(64)
);
CREATE INDEX eam_admin_history ON eam_admin_run(org_id, task, started_at);
