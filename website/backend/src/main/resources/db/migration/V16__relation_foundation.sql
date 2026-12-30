CREATE TABLE eam_relation_type (
    code VARCHAR(80) PRIMARY KEY,
    name VARCHAR(160) NOT NULL,
    category VARCHAR(24) NOT NULL,
    directed BOOLEAN NOT NULL DEFAULT TRUE,
    inverse_code VARCHAR(80),
    source_types_json TEXT,
    target_types_json TEXT,
    impact_mode VARCHAR(16) NOT NULL DEFAULT 'NONE',
    default_strength INTEGER NOT NULL DEFAULT 3,
    sort_no INTEGER NOT NULL DEFAULT 100,
    color VARCHAR(16) NOT NULL DEFAULT '#8a95a5',
    dash_style VARCHAR(32) NOT NULL DEFAULT '',
    active BOOLEAN NOT NULL DEFAULT TRUE,
    description VARCHAR(1000)
);

INSERT INTO eam_relation_type
    (code, name, category, directed, inverse_code, source_types_json, target_types_json, impact_mode, sort_no)
VALUES
    ('IN_TOPIC', '所属专题', 'HIERARCHY', TRUE, NULL, NULL, NULL, 'NONE', 10),
    ('IN_DOMAIN', '所属领域', 'HIERARCHY', TRUE, NULL, NULL, NULL, 'NONE', 20),
    ('BELONGS_TO_OBJECT', '归属业务对象', 'HIERARCHY', TRUE, NULL, NULL, NULL, 'NONE', 30),
    ('PART_OF', '隶属', 'HIERARCHY', TRUE, 'CONTAINS', NULL, NULL, 'NONE', 40),
    ('CONTAINS', '包含', 'HIERARCHY', TRUE, 'PART_OF', NULL, NULL, 'NONE', 50),
    ('TREE_PARENT', '目录上级', 'HIERARCHY', TRUE, NULL, NULL, NULL, 'NONE', 60),
    ('CORRESPONDS_TO', '产品映射', 'ASSOCIATION', TRUE, NULL, NULL, NULL, 'NONE', 70),
    ('SEQUENCE', '顺序流', 'STRUCTURE', TRUE, NULL, NULL, NULL, 'NONE', 80),
    ('PARALLEL', '并行流', 'STRUCTURE', TRUE, NULL, NULL, NULL, 'NONE', 90),
    ('EXCLUSIVE', '排他流', 'STRUCTURE', TRUE, NULL, NULL, NULL, 'NONE', 100),
    ('USES_COMPONENT', '使用产品组件', 'STRUCTURE', TRUE, NULL, '["PRODUCT"]', '["PRODUCT_COMPONENT"]', 'NONE', 110),
    ('HAS_CONDITION', '包含产品条件', 'STRUCTURE', TRUE, NULL, '["PRODUCT_COMPONENT"]', '["PRODUCT_CONDITION"]', 'NONE', 120),
    ('HAS_INFO', '配置产品信息', 'STRUCTURE', TRUE, NULL, '["PRODUCT"]', '["PRODUCT_INFO"]', 'NONE', 130),
    ('CONFIGURES_CONDITION', '实例化产品条件', 'STRUCTURE', TRUE, NULL, '["PRODUCT"]', '["PRODUCT_CONDITION"]', 'NONE', 140),
    ('REQUIRES', '关联能力', 'DEPENDENCY', TRUE, NULL, NULL, NULL, 'BOTH', 150),
    ('REALIZED_BY', '实现能力', 'DEPENDENCY', TRUE, NULL, NULL, NULL, 'BOTH', 160),
    ('DEPENDS_ON', '依赖', 'DEPENDENCY', TRUE, NULL, NULL, NULL, 'BOTH', 170),
    ('SUPPORTS', '支撑', 'DEPENDENCY', TRUE, NULL, NULL, NULL, 'BOTH', 180),
    ('READS', '读取', 'DEPENDENCY', TRUE, NULL, NULL, NULL, 'BOTH', 190),
    ('WRITES', '写入', 'DEPENDENCY', TRUE, NULL, NULL, NULL, 'BOTH', 200),
    ('CALLS', '调用', 'DEPENDENCY', TRUE, NULL, NULL, NULL, 'BOTH', 210),
    ('PROVIDES', '提供', 'DEPENDENCY', TRUE, NULL, NULL, NULL, 'BOTH', 220),
    ('HOSTS', '承载', 'DEPENDENCY', TRUE, NULL, NULL, NULL, 'BOTH', 230),
    ('FLOWS_TO', '流向', 'DEPENDENCY', TRUE, NULL, NULL, NULL, 'BOTH', 240),
    ('MAPS_TO', '映射', 'DEPENDENCY', TRUE, NULL, NULL, NULL, 'BOTH', 250),
    ('TRIGGERS', '触发', 'DEPENDENCY', TRUE, NULL, NULL, NULL, 'BOTH', 260),
    ('OPERATES', '操作', 'ASSOCIATION', TRUE, NULL, NULL, NULL, 'BOTH', 270),
    ('RELATES_TO', '关联', 'ASSOCIATION', FALSE, NULL, NULL, NULL, 'BOTH', 280),
    ('PRIMARY_ENTITY', '主要责任实体', 'ASSOCIATION', TRUE, NULL, NULL, NULL, 'BOTH', 290),
    ('INPUT_ENTITY', '输入实体', 'ASSOCIATION', TRUE, NULL, NULL, NULL, 'BOTH', 300),
    ('OUTPUT_ENTITY', '输出实体', 'ASSOCIATION', TRUE, NULL, NULL, NULL, 'BOTH', 310);

-- Retain legacy relation codes as explicitly registered types. Unknown types are
-- displayable and editable, but they do not enter impact propagation until an
-- administrator reviews their category and impact mode.
INSERT INTO eam_relation_type
    (code, name, category, directed, source_types_json, target_types_json, impact_mode, sort_no, active)
SELECT DISTINCT UPPER(r.relation_type), UPPER(r.relation_type), 'OTHER', TRUE, NULL, NULL, 'NONE', 900, TRUE
FROM eam_relation_version r
WHERE NOT EXISTS (
    SELECT 1 FROM eam_relation_type t WHERE t.code = UPPER(r.relation_type)
);

UPDATE eam_relation_type SET color = '#2f80c2', dash_style = '' WHERE category = 'HIERARCHY';
UPDATE eam_relation_type SET color = '#d97706', dash_style = '6 4' WHERE category = 'DEPENDENCY';
UPDATE eam_relation_type SET color = '#1f9d55', dash_style = '' WHERE category = 'ASSOCIATION';
UPDATE eam_relation_type SET color = '#8a95a5', dash_style = '2 3' WHERE category = 'STRUCTURE';
UPDATE eam_relation_type SET color = '#94a3b8', dash_style = '2 3' WHERE category = 'OTHER';
