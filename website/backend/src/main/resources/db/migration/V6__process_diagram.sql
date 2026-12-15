CREATE TABLE eam_process_diagram (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    org_id VARCHAR(36) NOT NULL,
    asset_id VARCHAR(36),
    topic VARCHAR(200),
    title VARCHAR(400) NOT NULL,
    source_file_id VARCHAR(36) NOT NULL,
    source_file_name VARCHAR(400) NOT NULL,
    relative_path VARCHAR(1000),
    slide_no INTEGER NOT NULL,
    page_kind VARCHAR(60),
    width DOUBLE PRECISION NOT NULL,
    height DOUBLE PRECISION NOT NULL,
    flow_json TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    UNIQUE (org_id, source_file_id, slide_no)
);
CREATE INDEX eam_process_diagram_asset_idx ON eam_process_diagram (org_id, asset_id);
