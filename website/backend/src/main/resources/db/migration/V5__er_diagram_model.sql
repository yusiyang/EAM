CREATE TABLE eam_er_import (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    source_set VARCHAR(120) NOT NULL,
    package_version VARCHAR(120),
    reason VARCHAR(2000) NOT NULL,
    mode VARCHAR(32) NOT NULL DEFAULT 'ER_INCREMENTAL',
    creator_id VARCHAR(36) NOT NULL,
    base_baseline_id VARCHAR(36),
    state VARCHAR(32) NOT NULL,
    phase VARCHAR(32) NOT NULL,
    revision INTEGER NOT NULL DEFAULT 1,
    package_hash VARCHAR(64),
    file_count INTEGER NOT NULL DEFAULT 0,
    page_count INTEGER NOT NULL DEFAULT 0,
    card_count INTEGER NOT NULL DEFAULT 0,
    field_count INTEGER NOT NULL DEFAULT 0,
    edge_count INTEGER NOT NULL DEFAULT 0,
    issue_count INTEGER NOT NULL DEFAULT 0,
    error_count INTEGER NOT NULL DEFAULT 0,
    stats_json TEXT,
    snapshot_json TEXT,
    snapshot_digest VARCHAR(128),
    round_number INTEGER NOT NULL DEFAULT 0,
    published_baseline_id VARCHAR(36),
    error_message VARCHAR(2000),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX eam_er_import_org_idx ON eam_er_import (org_id, created_at);

CREATE TABLE eam_er_file (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    relative_path VARCHAR(1000) NOT NULL,
    file_name VARCHAR(400) NOT NULL,
    sha256 VARCHAR(64) NOT NULL,
    size_bytes BIGINT NOT NULL,
    storage_key VARCHAR(600) NOT NULL,
    topic VARCHAR(200),
    state VARCHAR(24) NOT NULL,
    error_message VARCHAR(2000),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX eam_er_file_batch_idx ON eam_er_file (org_id, batch_id);

CREATE TABLE eam_er_object (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    kind VARCHAR(32) NOT NULL,
    stable_key VARCHAR(500) NOT NULL,
    owner_id VARCHAR(36),
    target_id VARCHAR(36),
    current_version INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (org_id, kind, stable_key)
);
CREATE INDEX eam_er_object_owner_idx ON eam_er_object (org_id, kind, owner_id);
CREATE INDEX eam_er_object_target_idx ON eam_er_object (org_id, kind, target_id);

CREATE TABLE eam_er_version (
    org_id VARCHAR(36) NOT NULL,
    object_id VARCHAR(36) NOT NULL,
    version_no INTEGER NOT NULL,
    name VARCHAR(400) NOT NULL,
    payload_json TEXT NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    batch_id VARCHAR(36),
    status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (org_id, object_id, version_no)
);

CREATE TABLE eam_er_baseline_member (
    org_id VARCHAR(36) NOT NULL,
    baseline_id VARCHAR(36) NOT NULL,
    object_kind VARCHAR(32) NOT NULL,
    object_id VARCHAR(36) NOT NULL,
    version_no INTEGER NOT NULL,
    PRIMARY KEY (baseline_id, object_kind, object_id)
);
CREATE INDEX eam_er_bm_baseline_idx ON eam_er_baseline_member (org_id, baseline_id, object_kind);

CREATE TABLE eam_er_candidate (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    kind VARCHAR(32) NOT NULL,
    stable_key VARCHAR(500) NOT NULL,
    name VARCHAR(400),
    target_id VARCHAR(36),
    target_version INTEGER,
    action VARCHAR(32) NOT NULL,
    state VARCHAR(24) NOT NULL,
    revision INTEGER NOT NULL DEFAULT 1,
    source_json TEXT,
    proposed_json TEXT NOT NULL,
    before_json TEXT,
    content_hash VARCHAR(64),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (batch_id, kind, stable_key)
);
CREATE INDEX eam_er_candidate_batch_idx ON eam_er_candidate (org_id, batch_id, kind, state);

CREATE TABLE eam_er_issue (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    rule_code VARCHAR(32) NOT NULL,
    severity VARCHAR(16) NOT NULL,
    state VARCHAR(24) NOT NULL DEFAULT 'OPEN',
    message VARCHAR(2000) NOT NULL,
    candidate_id VARCHAR(36),
    diagram_key VARCHAR(300),
    page_no INTEGER,
    occurrence_no INTEGER,
    detail_json TEXT,
    resolution_json TEXT,
    resolved_by VARCHAR(36),
    resolved_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX eam_er_issue_batch_idx ON eam_er_issue (org_id, batch_id, state, rule_code);

CREATE TABLE eam_er_decision (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    candidate_id VARCHAR(36),
    issue_id VARCHAR(36),
    action VARCHAR(40) NOT NULL,
    reason VARCHAR(2000),
    actor_id VARCHAR(36) NOT NULL,
    detail_json TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE eam_er_mapping_rule (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    source_set VARCHAR(120) NOT NULL,
    kind VARCHAR(32) NOT NULL,
    source_key VARCHAR(500) NOT NULL,
    target_id VARCHAR(36) NOT NULL,
    confirmed_by VARCHAR(36) NOT NULL,
    confirmed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (org_id, source_set, kind, source_key)
);

CREATE TABLE eam_er_review (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    round_number INTEGER NOT NULL,
    reviewer_id VARCHAR(36) NOT NULL,
    decision VARCHAR(24) NOT NULL,
    digest VARCHAR(128) NOT NULL,
    comment VARCHAR(2000),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE eam_er_request (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    actor_id VARCHAR(36) NOT NULL,
    operation VARCHAR(60) NOT NULL,
    request_key VARCHAR(120) NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    result_ref VARCHAR(120) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (org_id, actor_id, operation, request_key)
);

CREATE TABLE eam_er_release (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    round_number INTEGER NOT NULL,
    digest VARCHAR(128) NOT NULL,
    baseline_id VARCHAR(36) NOT NULL,
    stats_json TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (org_id, batch_id, round_number)
);
