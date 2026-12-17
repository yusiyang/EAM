CREATE TABLE eam_project_detail (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    project_id VARCHAR(36) NOT NULL,
    project_revision BIGINT NOT NULL,
    kind VARCHAR(32) NOT NULL,
    payload_json TEXT NOT NULL,
    actor_name VARCHAR(200) NOT NULL,
    actor_id VARCHAR(36) NOT NULL,
    recorded_at TIMESTAMP WITH TIME ZONE NOT NULL,
    FOREIGN KEY (org_id, project_id) REFERENCES eam_project (org_id, id),
    FOREIGN KEY (actor_id) REFERENCES eam_user (id)
);
CREATE INDEX eam_project_detail_history ON eam_project_detail (org_id, project_id, kind, id);
