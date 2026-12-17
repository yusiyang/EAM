CREATE TABLE eam_approval_request (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL REFERENCES eam_org_scope(org_id),
    kind VARCHAR(16) NOT NULL CHECK (kind IN ('ACCESS','ACCOUNT')),
    applicant_id VARCHAR(36) NOT NULL REFERENCES eam_user(id),
    subject VARCHAR(200) NOT NULL,
    reason VARCHAR(2000) NOT NULL,
    state VARCHAR(16) NOT NULL CHECK (state IN ('DRAFT','PENDING','APPROVED','RETURNED')),
    assignee_id VARCHAR(36) REFERENCES eam_user(id),
    revision INTEGER NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CHECK (assignee_id IS NULL OR assignee_id <> applicant_id)
);
CREATE INDEX eam_approval_inbox ON eam_approval_request(org_id,state,applicant_id);

-- Append only. Keep prior rounds and the identities at the time of each action.
CREATE TABLE eam_approval_event (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL REFERENCES eam_org_scope(org_id),
    source_kind VARCHAR(24) NOT NULL,
    source_id VARCHAR(36) NOT NULL,
    ticket_key VARCHAR(300) NOT NULL,
    actor_id VARCHAR(36) NOT NULL REFERENCES eam_user(id),
    actor_name VARCHAR(200) NOT NULL,
    operation VARCHAR(24) NOT NULL,
    opinion VARCHAR(2000) NOT NULL,
    recipient_id VARCHAR(36),
    recorded_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX eam_approval_history ON eam_approval_event(org_id,source_kind,source_id,recorded_at);
