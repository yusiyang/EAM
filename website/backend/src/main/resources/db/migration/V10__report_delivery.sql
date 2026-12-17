CREATE TABLE eam_report_design (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL REFERENCES eam_org_scope(org_id),
    owner_id VARCHAR(36) NOT NULL REFERENCES eam_user(id),
    kind VARCHAR(12) NOT NULL,
    spec TEXT NOT NULL,
    next_at TIMESTAMP WITH TIME ZONE,
    revision INTEGER NOT NULL
);
CREATE INDEX eam_report_due ON eam_report_design(kind,next_at);
CREATE TABLE eam_report_delivery (
    id VARCHAR(36) PRIMARY KEY,
    plan_id VARCHAR(36) NOT NULL REFERENCES eam_report_design(id),
    recipient VARCHAR(36) NOT NULL REFERENCES eam_user(id),
    recipient_role VARCHAR(24) NOT NULL,
    channel VARCHAR(12) NOT NULL,
    requested_at TIMESTAMP WITH TIME ZONE NOT NULL,
    generated_at TIMESTAMP WITH TIME ZONE,
    opened_at TIMESTAMP WITH TIME ZONE,
    state VARCHAR(16) NOT NULL,
    attempts INTEGER NOT NULL,
    retry_at TIMESTAMP WITH TIME ZONE,
    fault VARCHAR(64),
    spec TEXT NOT NULL
);
CREATE INDEX eam_delivery_due ON eam_report_delivery(retry_at);
CREATE INDEX eam_delivery_plan ON eam_report_delivery(plan_id,requested_at);
CREATE TABLE eam_report_health_watch (
    org_id VARCHAR(36) PRIMARY KEY REFERENCES eam_org_scope(org_id),
    owner_id VARCHAR(36) NOT NULL REFERENCES eam_user(id),
    next_at TIMESTAMP WITH TIME ZONE NOT NULL,
    last_result VARCHAR(64)
);
