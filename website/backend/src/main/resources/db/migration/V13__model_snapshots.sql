CREATE TABLE eam_model_snapshot (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    draft_id VARCHAR(36) NOT NULL,
    author_id VARCHAR(36) NOT NULL,
    revision INTEGER NOT NULL,
    title VARCHAR(100) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    payload TEXT NOT NULL,
    FOREIGN KEY (org_id, draft_id) REFERENCES eam_draft(org_id, id) ON DELETE CASCADE
);
CREATE INDEX eam_model_snapshot_history ON eam_model_snapshot(org_id, author_id, draft_id, created_at);
