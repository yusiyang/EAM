CREATE TABLE eam_project (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL REFERENCES eam_org_scope (org_id),
    code VARCHAR(64) NOT NULL,
    name VARCHAR(200) NOT NULL,
    status VARCHAR(32) NOT NULL,
    description VARCHAR(4000) NOT NULL,
    data_json TEXT NOT NULL,
    source_system VARCHAR(64),
    source_id VARCHAR(128),
    revision BIGINT NOT NULL CHECK (revision > 0),
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (org_id, id),
    UNIQUE (org_id, code),
    UNIQUE (org_id, source_system, source_id),
    CHECK ((source_system IS NULL AND source_id IS NULL) OR
           (source_system IS NOT NULL AND source_id IS NOT NULL))
);

CREATE TABLE eam_operation (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL REFERENCES eam_org_scope (org_id),
    collection VARCHAR(48) NOT NULL,
    code VARCHAR(64) NOT NULL,
    name VARCHAR(200) NOT NULL,
    status VARCHAR(32) NOT NULL,
    description VARCHAR(4000) NOT NULL,
    data_json TEXT NOT NULL,
    project_id VARCHAR(36),
    risk_id VARCHAR(36),
    risk_severity VARCHAR(12),
    next_run_at TIMESTAMP WITH TIME ZONE,
    revision BIGINT NOT NULL CHECK (revision > 0),
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (org_id, id),
    UNIQUE (org_id, collection, code),
    FOREIGN KEY (org_id, project_id) REFERENCES eam_project (org_id, id),
    FOREIGN KEY (org_id, risk_id) REFERENCES eam_operation (org_id, id),
    CHECK ((collection = 'risks' AND risk_severity IS NOT NULL) OR
           (collection <> 'risks' AND risk_severity IS NULL)),
    CHECK ((collection = 'remediations' AND risk_id IS NOT NULL) OR
           (collection <> 'remediations' AND risk_id IS NULL)),
    CHECK (next_run_at IS NULL OR (collection = 'report-schedules' AND status = 'ENABLED'))
);

CREATE INDEX eam_operation_org_status_idx ON eam_operation (org_id, collection, status);
CREATE INDEX eam_operation_project_idx ON eam_operation (org_id, project_id, collection, status);
CREATE INDEX eam_operation_risk_idx ON eam_operation (org_id, risk_id, status);
CREATE INDEX eam_operation_due_idx ON eam_operation (collection, status, next_run_at);

CREATE TABLE eam_catalog_audit (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    collection VARCHAR(48) NOT NULL,
    record_id VARCHAR(36) NOT NULL,
    actor_id VARCHAR(36) NOT NULL,
    actor_name VARCHAR(200) NOT NULL,
    action VARCHAR(48) NOT NULL,
    comment_text VARCHAR(2000) NOT NULL,
    evidence_json TEXT,
    before_json TEXT,
    after_json TEXT NOT NULL,
    revision BIGINT NOT NULL,
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX eam_catalog_audit_record_idx ON eam_catalog_audit (org_id, collection, record_id, id);

CREATE TABLE eam_report_job (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    schedule_id VARCHAR(36) NOT NULL,
    schedule_revision BIGINT NOT NULL,
    trigger_type VARCHAR(12) NOT NULL CHECK (trigger_type IN ('MANUAL', 'SCHEDULED')),
    dispatch_key VARCHAR(128) NOT NULL,
    request_comment VARCHAR(2000) NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED')),
    schedule_json TEXT NOT NULL,
    scheduled_for TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (org_id, schedule_id, trigger_type, dispatch_key),
    FOREIGN KEY (org_id, schedule_id) REFERENCES eam_operation (org_id, id)
);

CREATE INDEX eam_report_job_schedule_idx ON eam_report_job (org_id, schedule_id, created_at);
CREATE INDEX eam_report_job_queue_idx ON eam_report_job (status, scheduled_for);
