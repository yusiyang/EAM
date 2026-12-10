CREATE TABLE eam_org_scope (
    org_id VARCHAR(36) PRIMARY KEY,
    current_baseline_id VARCHAR(36)
);

CREATE TABLE eam_user (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL REFERENCES eam_org_scope (org_id),
    username VARCHAR(80) NOT NULL UNIQUE,
    display_name VARCHAR(160) NOT NULL,
    role VARCHAR(24) NOT NULL CHECK (role IN ('ADMIN', 'REVIEWER', 'DESIGNER', 'VIEWER')),
    password_hash VARCHAR(255) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX eam_user_org_idx ON eam_user (org_id, username);

CREATE TABLE eam_session (
    token_hash VARCHAR(64) PRIMARY KEY,
    user_id VARCHAR(36) NOT NULL REFERENCES eam_user (id),
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX eam_session_expiry_idx ON eam_session (expires_at);

CREATE TABLE eam_asset (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL REFERENCES eam_org_scope (org_id),
    domain VARCHAR(24) NOT NULL,
    asset_type VARCHAR(80) NOT NULL,
    code VARCHAR(80) NOT NULL,
    current_version INTEGER NOT NULL CHECK (current_version > 0),
    UNIQUE (org_id, id),
    UNIQUE (org_id, domain, code)
);

CREATE TABLE eam_asset_version (
    org_id VARCHAR(36) NOT NULL,
    asset_id VARCHAR(36) NOT NULL,
    version_number INTEGER NOT NULL CHECK (version_number > 0),
    asset_name VARCHAR(200) NOT NULL,
    status VARCHAR(24) NOT NULL,
    attributes_json TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (org_id, asset_id, version_number),
    FOREIGN KEY (org_id, asset_id) REFERENCES eam_asset (org_id, id)
);

CREATE TABLE eam_relation_version (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    source_id VARCHAR(36) NOT NULL,
    source_version INTEGER NOT NULL,
    target_id VARCHAR(36) NOT NULL,
    relation_type VARCHAR(80) NOT NULL,
    UNIQUE (org_id, source_id, source_version, target_id, relation_type),
    FOREIGN KEY (org_id, source_id, source_version) REFERENCES eam_asset_version (org_id, asset_id, version_number),
    FOREIGN KEY (org_id, target_id) REFERENCES eam_asset (org_id, id)
);
CREATE INDEX eam_relation_target_idx ON eam_relation_version (org_id, target_id);

CREATE TABLE eam_baseline (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL REFERENCES eam_org_scope (org_id),
    sequence_number INTEGER NOT NULL,
    previous_id VARCHAR(36),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (org_id, id),
    UNIQUE (org_id, sequence_number),
    FOREIGN KEY (org_id, previous_id) REFERENCES eam_baseline (org_id, id)
);
ALTER TABLE eam_org_scope ADD FOREIGN KEY (org_id, current_baseline_id) REFERENCES eam_baseline (org_id, id);

CREATE TABLE eam_baseline_member (
    org_id VARCHAR(36) NOT NULL,
    baseline_id VARCHAR(36) NOT NULL,
    asset_id VARCHAR(36) NOT NULL,
    version_number INTEGER NOT NULL,
    PRIMARY KEY (org_id, baseline_id, asset_id),
    FOREIGN KEY (org_id, baseline_id) REFERENCES eam_baseline (org_id, id),
    FOREIGN KEY (org_id, asset_id, version_number) REFERENCES eam_asset_version (org_id, asset_id, version_number)
);

CREATE TABLE eam_draft (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL REFERENCES eam_org_scope (org_id),
    author_id VARCHAR(36) NOT NULL REFERENCES eam_user (id),
    asset_id VARCHAR(36) NOT NULL,
    base_version INTEGER,
    base_baseline_id VARCHAR(36),
    revision INTEGER NOT NULL,
    domain VARCHAR(24) NOT NULL,
    asset_type VARCHAR(80) NOT NULL,
    code VARCHAR(80) NOT NULL,
    asset_name VARCHAR(200) NOT NULL,
    attributes_json TEXT NOT NULL,
    relations_json TEXT NOT NULL,
    status VARCHAR(24) NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (org_id, id),
    FOREIGN KEY (org_id, base_baseline_id) REFERENCES eam_baseline (org_id, id)
);
CREATE INDEX eam_draft_author_idx ON eam_draft (org_id, author_id, updated_at);

CREATE TABLE eam_change (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL REFERENCES eam_org_scope (org_id),
    draft_id VARCHAR(36) NOT NULL UNIQUE,
    author_id VARCHAR(36) NOT NULL REFERENCES eam_user (id),
    project_id VARCHAR(36),
    reason VARCHAR(2000) NOT NULL,
    current_round INTEGER NOT NULL,
    status VARCHAR(32) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    baseline_id VARCHAR(36),
    UNIQUE (org_id, id),
    FOREIGN KEY (org_id, draft_id) REFERENCES eam_draft (org_id, id),
    FOREIGN KEY (org_id, baseline_id) REFERENCES eam_baseline (org_id, id)
);
CREATE INDEX eam_change_status_idx ON eam_change (org_id, status, created_at);

CREATE TABLE eam_change_round (
    org_id VARCHAR(36) NOT NULL,
    change_id VARCHAR(36) NOT NULL,
    round_number INTEGER NOT NULL,
    draft_revision INTEGER NOT NULL,
    reference_baseline_id VARCHAR(36),
    snapshot_json TEXT NOT NULL,
    previous_json TEXT,
    validation_json TEXT NOT NULL,
    impact_json TEXT NOT NULL,
    reason VARCHAR(2000) NOT NULL,
    project_id VARCHAR(36),
    project_status VARCHAR(80),
    submitted_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (org_id, change_id, round_number),
    FOREIGN KEY (org_id, change_id) REFERENCES eam_change (org_id, id),
    FOREIGN KEY (org_id, reference_baseline_id) REFERENCES eam_baseline (org_id, id)
);

CREATE TABLE eam_review (
    org_id VARCHAR(36) NOT NULL,
    change_id VARCHAR(36) NOT NULL,
    round_number INTEGER NOT NULL,
    reviewer_id VARCHAR(36) NOT NULL REFERENCES eam_user (id),
    decision VARCHAR(12) NOT NULL CHECK (decision IN ('APPROVE', 'RETURN')),
    review_comment VARCHAR(2000) NOT NULL,
    decided_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (org_id, change_id, round_number),
    FOREIGN KEY (org_id, change_id, round_number) REFERENCES eam_change_round (org_id, change_id, round_number)
);

CREATE TABLE eam_release_job (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    change_id VARCHAR(36) NOT NULL,
    round_number INTEGER NOT NULL,
    status VARCHAR(24) NOT NULL,
    attempts INTEGER NOT NULL,
    last_error VARCHAR(200),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (org_id, change_id, round_number),
    FOREIGN KEY (org_id, change_id, round_number) REFERENCES eam_change_round (org_id, change_id, round_number)
);
CREATE INDEX eam_release_job_org_idx ON eam_release_job (org_id, created_at);

CREATE TABLE eam_audit (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL REFERENCES eam_org_scope (org_id),
    actor_id VARCHAR(36) NOT NULL REFERENCES eam_user (id),
    action VARCHAR(80) NOT NULL,
    entity_type VARCHAR(32) NOT NULL,
    entity_id VARCHAR(36) NOT NULL,
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
    details_json TEXT NOT NULL
);
CREATE INDEX eam_audit_org_idx ON eam_audit (org_id, occurred_at);

CREATE TABLE eam_outbox (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL REFERENCES eam_org_scope (org_id),
    event_type VARCHAR(80) NOT NULL,
    aggregate_id VARCHAR(36) NOT NULL,
    aggregate_revision INTEGER NOT NULL,
    payload_json TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (org_id, event_type, aggregate_id, aggregate_revision)
);

CREATE TABLE eam_simulation_run (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL REFERENCES eam_org_scope (org_id),
    actor_id VARCHAR(36) NOT NULL REFERENCES eam_user (id),
    asset_id VARCHAR(36) NOT NULL,
    baseline_id VARCHAR(36) NOT NULL,
    max_depth INTEGER NOT NULL,
    scenario VARCHAR(200) NOT NULL,
    result_json TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    FOREIGN KEY (org_id, baseline_id, asset_id) REFERENCES eam_baseline_member (org_id, baseline_id, asset_id)
);
CREATE INDEX eam_simulation_org_idx ON eam_simulation_run (org_id, created_at);
