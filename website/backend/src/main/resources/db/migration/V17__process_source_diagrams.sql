CREATE TABLE eam_process_source_diagram (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    asset_id VARCHAR(36) NOT NULL,
    title VARCHAR(400) NOT NULL,
    origin VARCHAR(24) NOT NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE',
    replaces_import_id VARCHAR(36),
    current_version INTEGER NOT NULL DEFAULT 1,
    created_by VARCHAR(36) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    legacy_local_id VARCHAR(120),
    CONSTRAINT fk_process_source_org FOREIGN KEY (org_id) REFERENCES eam_org_scope (org_id),
    CONSTRAINT fk_process_source_asset FOREIGN KEY (org_id, asset_id) REFERENCES eam_asset (org_id, id),
    CONSTRAINT uq_process_source_orgid UNIQUE (org_id, id),
    CONSTRAINT uq_process_source_legacy UNIQUE (org_id, legacy_local_id)
);
CREATE INDEX process_source_asset_idx ON eam_process_source_diagram (org_id, asset_id, status);
CREATE INDEX process_source_import_idx ON eam_process_source_diagram (org_id, replaces_import_id);

CREATE TABLE eam_process_source_diagram_version (
    id VARCHAR(36) PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    diagram_id VARCHAR(36) NOT NULL,
    version_no INTEGER NOT NULL,
    content_kind VARCHAR(24) NOT NULL,
    attachment_id VARCHAR(36),
    file_name VARCHAR(400),
    media_type VARCHAR(120),
    width DOUBLE PRECISION,
    height DOUBLE PRECISION,
    flow_json TEXT,
    bpmn_json TEXT,
    created_by VARCHAR(36) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    change_note VARCHAR(1000),
    CONSTRAINT fk_process_source_version_diagram FOREIGN KEY (org_id, diagram_id)
        REFERENCES eam_process_source_diagram (org_id, id),
    CONSTRAINT uq_process_source_version UNIQUE (org_id, diagram_id, version_no)
);
CREATE INDEX process_source_version_idx ON eam_process_source_diagram_version (org_id, diagram_id, version_no);
