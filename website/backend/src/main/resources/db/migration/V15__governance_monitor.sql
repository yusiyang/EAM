CREATE TABLE eam_review_route (
    org_id VARCHAR(36) NOT NULL,
    change_id VARCHAR(36) NOT NULL,
    step_no INTEGER NOT NULL,
    reviewer_id VARCHAR(36) NOT NULL REFERENCES eam_user(id),
    PRIMARY KEY(org_id, change_id, step_no),
    UNIQUE(org_id, change_id, reviewer_id),
    FOREIGN KEY(org_id, change_id) REFERENCES eam_change(org_id, id)
);
CREATE TABLE eam_review_step (
    org_id VARCHAR(36) NOT NULL,
    change_id VARCHAR(36) NOT NULL,
    round_number INTEGER NOT NULL,
    step_no INTEGER NOT NULL,
    opinion VARCHAR(2000) NOT NULL,
    decided_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY(org_id, change_id, round_number, step_no),
    FOREIGN KEY(org_id, change_id, step_no) REFERENCES eam_review_route(org_id, change_id, step_no),
    FOREIGN KEY(org_id, change_id, round_number) REFERENCES eam_change_round(org_id, change_id, round_number)
);
CREATE TABLE eam_governance_file (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    change_id VARCHAR(36) NOT NULL,
    round_number INTEGER NOT NULL,
    author_id VARCHAR(36) NOT NULL REFERENCES eam_user(id),
    filename VARCHAR(240) NOT NULL,
    payload TEXT NOT NULL,
    FOREIGN KEY(org_id, change_id, round_number) REFERENCES eam_change_round(org_id, change_id, round_number)
);
CREATE TABLE eam_disposition_file (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    operation_id VARCHAR(36) NOT NULL,
    revision BIGINT NOT NULL,
    author_id VARCHAR(36) NOT NULL REFERENCES eam_user(id),
    filename VARCHAR(240) NOT NULL,
    payload TEXT NOT NULL,
    FOREIGN KEY(org_id,operation_id) REFERENCES eam_operation(org_id,id)
);
CREATE TABLE eam_monitor_run (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    baseline_id VARCHAR(36) NOT NULL,
    actor_id VARCHAR(36) REFERENCES eam_user(id),
    started_at TIMESTAMP WITH TIME ZONE NOT NULL,
    finished_at TIMESTAMP WITH TIME ZONE,
    total INTEGER NOT NULL,
    processed INTEGER NOT NULL DEFAULT 0,
    failed INTEGER NOT NULL DEFAULT 0,
    state VARCHAR(16) NOT NULL,
    findings TEXT,
    FOREIGN KEY(org_id,baseline_id) REFERENCES eam_baseline(org_id,id)
);
CREATE INDEX eam_monitor_history ON eam_monitor_run(org_id, started_at);
CREATE TABLE eam_monitor_task (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    asset_id VARCHAR(36) NOT NULL,
    version_number INTEGER NOT NULL,
    kind VARCHAR(16) NOT NULL,
    issue TEXT NOT NULL,
    owner_name VARCHAR(240),
    assignee VARCHAR(36) REFERENCES eam_user(id),
    state VARCHAR(16) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    due_at TIMESTAMP WITH TIME ZONE NOT NULL,
    reminded_at TIMESTAMP WITH TIME ZONE,
    note VARCHAR(2000),
    FOREIGN KEY(org_id,asset_id,version_number) REFERENCES eam_asset_version(org_id,asset_id,version_number)
);
CREATE INDEX eam_monitor_open ON eam_monitor_task(org_id,asset_id,kind,state);
