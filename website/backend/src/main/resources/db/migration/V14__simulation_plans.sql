ALTER TABLE eam_simulation_run ADD COLUMN report_notes TEXT;
ALTER TABLE eam_simulation_run ADD COLUMN emergency_plan TEXT;
ALTER TABLE eam_simulation_run ADD COLUMN comparison_json TEXT;
ALTER TABLE eam_simulation_run ADD COLUMN case_id VARCHAR(36) REFERENCES eam_operation(id);
ALTER TABLE eam_simulation_run ADD COLUMN report_revision INTEGER DEFAULT 0 NOT NULL;

CREATE TABLE eam_simulation_selection (
    change_id VARCHAR(36) PRIMARY KEY REFERENCES eam_change(id),
    run_id VARCHAR(36) NOT NULL UNIQUE REFERENCES eam_simulation_run(id),
    change_round INTEGER NOT NULL,
    actor_id VARCHAR(36) NOT NULL REFERENCES eam_user(id),
    selected_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE TABLE eam_simulation_assignment (
    run_id VARCHAR(36) NOT NULL REFERENCES eam_simulation_run(id),
    asset_id VARCHAR(36) NOT NULL,
    remediation_id VARCHAR(36) NOT NULL REFERENCES eam_operation(id),
    PRIMARY KEY(run_id, asset_id)
);
