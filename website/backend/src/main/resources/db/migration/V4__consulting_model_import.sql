DROP INDEX eam_relation_target_idx;
ALTER TABLE eam_relation_version RENAME TO eam_relation_version_v1;

CREATE TABLE eam_relation_version (
    id VARCHAR(36) NOT NULL,
    org_id VARCHAR(36) NOT NULL,
    source_id VARCHAR(36) NOT NULL,
    source_version INTEGER NOT NULL,
    target_id VARCHAR(36) NOT NULL,
    relation_type VARCHAR(80) NOT NULL,
    relation_key VARCHAR(120) NOT NULL,
    source_relation_id VARCHAR(120),
    relation_name VARCHAR(400),
    raw_type VARCHAR(200),
    metadata_json TEXT,
    CONSTRAINT pk_eam_relation_version_v4 PRIMARY KEY (id),
    CONSTRAINT uq_eam_relation_version_v4 UNIQUE (org_id, source_id, source_version, relation_key, target_id, relation_type),
    CONSTRAINT fk_eam_relation_source_v4 FOREIGN KEY (org_id, source_id, source_version)
        REFERENCES eam_asset_version (org_id, asset_id, version_number),
    CONSTRAINT fk_eam_relation_target_v4 FOREIGN KEY (org_id, target_id) REFERENCES eam_asset (org_id, id)
);
INSERT INTO eam_relation_version (id, org_id, source_id, source_version, target_id, relation_type, relation_key)
SELECT id, org_id, source_id, source_version, target_id, relation_type, LOWER(relation_type) FROM eam_relation_version_v1;
DROP TABLE eam_relation_version_v1;
CREATE INDEX eam_relation_target_v4_idx ON eam_relation_version (org_id, target_id);
CREATE INDEX eam_relation_key_v4_idx ON eam_relation_version (org_id, relation_key);

CREATE TABLE eam_model_schema (
    id VARCHAR(36) NOT NULL,
    schema_version VARCHAR(64) NOT NULL,
    domain VARCHAR(24) NOT NULL,
    asset_type VARCHAR(80) NOT NULL,
    level VARCHAR(16) NOT NULL,
    field_key VARCHAR(80) NOT NULL,
    label VARCHAR(200) NOT NULL,
    kind VARCHAR(32) NOT NULL,
    required BOOLEAN NOT NULL DEFAULT FALSE,
    options_json TEXT,
    order_no INTEGER NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    CONSTRAINT pk_eam_model_schema PRIMARY KEY (id),
    CONSTRAINT uq_eam_model_schema UNIQUE (schema_version, domain, asset_type, level, field_key)
);

CREATE TABLE eam_source_identity (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    source_set VARCHAR(120) NOT NULL,
    asset_type VARCHAR(80) NOT NULL,
    scope_key VARCHAR(200) NOT NULL,
    source_key VARCHAR(300) NOT NULL,
    source_value VARCHAR(400) NOT NULL,
    target_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36),
    origin VARCHAR(40) NOT NULL,
    confirmed_by VARCHAR(36),
    confirmed_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_eam_source_identity UNIQUE (org_id, source_set, asset_type, scope_key, source_key)
);

CREATE TABLE eam_import_batch (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    source_set VARCHAR(120) NOT NULL,
    package_version VARCHAR(120),
    mode VARCHAR(24) NOT NULL,
    topic VARCHAR(200),
    scope_key VARCHAR(200) NOT NULL DEFAULT '',
    reason VARCHAR(2000) NOT NULL,
    creator_id VARCHAR(36) NOT NULL,
    base_baseline_id VARCHAR(36),
    state VARCHAR(32) NOT NULL,
    phase VARCHAR(32) NOT NULL,
    revision INTEGER NOT NULL DEFAULT 1,
    package_hash VARCHAR(128),
    file_count INTEGER NOT NULL DEFAULT 0,
    slide_count INTEGER NOT NULL DEFAULT 0,
    sheet_count INTEGER NOT NULL DEFAULT 0,
    item_count INTEGER NOT NULL DEFAULT 0,
    link_count INTEGER NOT NULL DEFAULT 0,
    issue_count INTEGER NOT NULL DEFAULT 0,
    error_count INTEGER NOT NULL DEFAULT 0,
    stats_json TEXT,
    published_baseline_id VARCHAR(36),
    error_message VARCHAR(2000),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE eam_import_job (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    phase VARCHAR(32) NOT NULL,
    status VARCHAR(24) NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    last_error VARCHAR(2000),
    started_at TIMESTAMP WITH TIME ZONE,
    finished_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE eam_source_file (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    relative_path VARCHAR(1000) NOT NULL,
    file_name VARCHAR(400) NOT NULL,
    sha256 VARCHAR(64) NOT NULL,
    size_bytes BIGINT NOT NULL,
    media_kind VARCHAR(24) NOT NULL,
    storage_key VARCHAR(600) NOT NULL,
    topic VARCHAR(200),
    state VARCHAR(24) NOT NULL,
    error_message VARCHAR(2000),
    sheet_count INTEGER NOT NULL DEFAULT 0,
    page_count INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX eam_source_file_batch_idx ON eam_source_file (org_id, batch_id);

CREATE TABLE eam_source_sheet (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    file_id VARCHAR(36) NOT NULL,
    sheet_no INTEGER NOT NULL,
    sheet_name VARCHAR(300) NOT NULL,
    template_key VARCHAR(40),
    header_row INTEGER,
    row_count INTEGER NOT NULL DEFAULT 0,
    mapped_columns_json TEXT,
    stats_json TEXT,
    state VARCHAR(24) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX eam_source_sheet_batch_idx ON eam_source_sheet (org_id, batch_id);
CREATE INDEX eam_source_sheet_file_idx ON eam_source_sheet (org_id, file_id);

CREATE TABLE eam_source_row (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    sheet_id VARCHAR(36) NOT NULL,
    row_no INTEGER NOT NULL,
    cells_json TEXT NOT NULL,
    category VARCHAR(32) NOT NULL,
    disposition VARCHAR(32) NOT NULL,
    reason VARCHAR(1000),
    item_id VARCHAR(36),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX eam_source_row_sheet_idx ON eam_source_row (org_id, sheet_id, row_no);
CREATE INDEX eam_source_row_batch_idx ON eam_source_row (org_id, batch_id, category);

CREATE TABLE eam_source_supplement (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    file_id VARCHAR(36) NOT NULL,
    sheet_id VARCHAR(36),
    kind VARCHAR(40) NOT NULL,
    data_json TEXT NOT NULL,
    source_loc VARCHAR(200),
    reason VARCHAR(1000),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX eam_source_supplement_batch_idx ON eam_source_supplement (org_id, batch_id, kind);

CREATE TABLE eam_source_slide (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    file_id VARCHAR(36) NOT NULL,
    page_no INTEGER NOT NULL,
    title VARCHAR(400),
    page_kind VARCHAR(40) NOT NULL,
    text_content TEXT,
    elements_json TEXT,
    state VARCHAR(24) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX eam_source_slide_file_idx ON eam_source_slide (org_id, file_id, page_no);

CREATE TABLE eam_source_binding (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    file_id VARCHAR(36) NOT NULL,
    page_no INTEGER,
    sheet_id VARCHAR(36),
    row_no INTEGER,
    target_kind VARCHAR(40),
    target_id VARCHAR(36),
    relation_key VARCHAR(80),
    state VARCHAR(24) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX eam_source_binding_batch_idx ON eam_source_binding (org_id, batch_id);

CREATE TABLE eam_batch_item (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    asset_id VARCHAR(36) NOT NULL,
    domain VARCHAR(24) NOT NULL,
    asset_type VARCHAR(80) NOT NULL,
    level VARCHAR(16),
    code VARCHAR(80) NOT NULL,
    name VARCHAR(400) NOT NULL,
    scope_key VARCHAR(200) NOT NULL DEFAULT '',
    source_key VARCHAR(300),
    action VARCHAR(24) NOT NULL,
    state VARCHAR(24) NOT NULL,
    base_version INTEGER,
    attributes_json TEXT NOT NULL,
    before_json TEXT,
    diff_json TEXT,
    source_row_id VARCHAR(36),
    source_file_id VARCHAR(36),
    sheet_id VARCHAR(36),
    row_no INTEGER,
    parent_ref VARCHAR(400),
    issue_count INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX eam_batch_item_batch_idx ON eam_batch_item (org_id, batch_id, asset_type);
CREATE INDEX eam_batch_item_code_idx ON eam_batch_item (org_id, batch_id, domain, code);
CREATE INDEX eam_batch_item_name_idx ON eam_batch_item (org_id, batch_id, asset_type, name);

CREATE TABLE eam_batch_link (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    source_item_id VARCHAR(36) NOT NULL,
    target_ref VARCHAR(400),
    target_item_id VARCHAR(36),
    target_id VARCHAR(36),
    relation_key VARCHAR(80) NOT NULL,
    relation_type VARCHAR(80) NOT NULL,
    source_relation_id VARCHAR(120),
    relation_name VARCHAR(400),
    raw_type VARCHAR(200),
    metadata_json TEXT,
    source_loc VARCHAR(200),
    state VARCHAR(24) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX eam_batch_link_batch_idx ON eam_batch_link (org_id, batch_id, source_item_id);

CREATE TABLE eam_quality_issue (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    rule_code VARCHAR(64) NOT NULL,
    severity VARCHAR(16) NOT NULL,
    state VARCHAR(24) NOT NULL,
    message VARCHAR(2000) NOT NULL,
    source_file_id VARCHAR(36),
    sheet_id VARCHAR(36),
    row_no INTEGER,
    page_no INTEGER,
    item_id VARCHAR(36),
    detail_json TEXT,
    resolution_json TEXT,
    resolved_by VARCHAR(36),
    resolved_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX eam_quality_issue_batch_idx ON eam_quality_issue (org_id, batch_id, state, severity);

CREATE TABLE eam_batch_review (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    round_number INTEGER NOT NULL,
    unit_key VARCHAR(80) NOT NULL,
    reviewer_id VARCHAR(36) NOT NULL,
    decision VARCHAR(24) NOT NULL,
    comment VARCHAR(2000),
    digest VARCHAR(128),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX eam_batch_review_idx ON eam_batch_review (org_id, batch_id, round_number);

CREATE TABLE eam_batch_submission (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    round_number INTEGER NOT NULL,
    base_baseline_id VARCHAR(36),
    digest VARCHAR(128) NOT NULL,
    snapshot_json TEXT NOT NULL,
    state VARCHAR(24) NOT NULL,
    reason VARCHAR(2000),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX eam_batch_submission_idx ON eam_batch_submission (org_id, batch_id, round_number);

CREATE TABLE eam_model_release (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    baseline_id VARCHAR(36) NOT NULL,
    model_key VARCHAR(120) NOT NULL,
    scope_key VARCHAR(200),
    package_version VARCHAR(120),
    stats_json TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX eam_model_release_baseline_idx ON eam_model_release (org_id, baseline_id);
