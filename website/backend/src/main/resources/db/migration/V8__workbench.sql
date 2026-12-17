ALTER TABLE eam_audit ADD COLUMN client_ip VARCHAR(64);
ALTER TABLE eam_audit ADD COLUMN page_path VARCHAR(256);
ALTER TABLE eam_catalog_audit ADD COLUMN client_ip VARCHAR(64);
ALTER TABLE eam_catalog_audit ADD COLUMN page_path VARCHAR(256);
CREATE INDEX eam_audit_person ON eam_audit (org_id, actor_id, occurred_at);
CREATE INDEX eam_catalog_person ON eam_catalog_audit (org_id, actor_id, occurred_at);

CREATE TABLE eam_personal_setting (
    org_id VARCHAR(36) NOT NULL REFERENCES eam_org_scope(org_id),
    user_id VARCHAR(36) NOT NULL REFERENCES eam_user(id),
    setting_key VARCHAR(48) NOT NULL,
    settings_json TEXT NOT NULL,
    PRIMARY KEY (org_id, user_id, setting_key)
);
CREATE TABLE eam_inbox (
    org_id VARCHAR(36) NOT NULL REFERENCES eam_org_scope(org_id),
    user_id VARCHAR(36) NOT NULL,
    message_key VARCHAR(180) NOT NULL,
    category VARCHAR(24) NOT NULL,
    title TEXT NOT NULL,
    destination TEXT NOT NULL,
    urgent BOOLEAN NOT NULL,
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
    read_at TIMESTAMP WITH TIME ZONE,
    PRIMARY KEY (org_id, user_id, message_key)
);
CREATE INDEX eam_inbox_user ON eam_inbox (org_id, user_id, urgent, occurred_at);
