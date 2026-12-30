package com.eam.core;

import static com.eam.core.CoreData.error;

import com.eam.core.CoreData.Asset;
import com.eam.core.CoreData.Relation;
import com.eam.security.Access.CurrentUser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ProductStructureService {
    private static final List<String> STRUCTURE_TYPES = List.of(
            "PRODUCT_CATEGORY", "PRODUCT_COMPONENT", "PRODUCT_CONDITION", "PRODUCT_INFO");
    private static final List<String> STRUCTURE_RELATIONS = List.of(
            "USES_COMPONENT", "HAS_CONDITION", "HAS_INFO", "CONFIGURES_CONDITION");
    private static final Map<String, String> CONDITION_ALIASES = Map.of(
            "币种", "产品支持币种",
            "用途", "贷款用途",
            "是否循环贷款", "是否循环",
            "是否符合绿色产业标准", "环保标识");
    private static final Pattern REMARK_TOKEN = Pattern.compile("[「『【]([^」』】]+)[」』】]");

    private final CoreData data;
    private final Modeling modeling;
    private volatile JsonNode seedCache;

    ProductStructureService(CoreData data, Modeling modeling) {
        this.data = data;
        this.modeling = modeling;
    }

    record StructureRelation(String id, String sourceId, String sourceCode, String sourceName,
                             String targetId, String targetCode, String targetName,
                             String type, String relationKey, JsonNode metadata) {}

    record View(String baselineId, List<Asset> categories, List<Asset> components,
                List<Asset> conditions, List<Asset> infos,
                List<StructureRelation> productComponents, List<StructureRelation> componentConditions,
                List<StructureRelation> productInfos, List<StructureRelation> conditionConfigurations,
                List<String> productOrder) {}

    record ConditionConfig(String conditionId, String value, Boolean override, Boolean required,
                           String source, String remark) {}

    record CompositionRequest(Integer revision, List<String> componentIds, List<String> infoIds,
                              List<ConditionConfig> conditions) {}

    record ComponentConditionsRequest(Integer revision, List<String> conditionIds) {}

    record BootstrapResult(boolean dryRun, boolean applied, boolean alreadyInitialized,
                           String baselineId, String previousBaselineId,
                           int assets, int categories, int components, int conditions, int infos,
                           int treeRelations, int productComponents, int componentConditions,
                           int productInfos, int conditionConfigurations, int relations,
                           List<String> repairs, List<String> warnings) {}

    private record AssetPlan(String code, String type, String name, String seedId, ObjectNode attributes) {}

    private record ExistingAsset(String id, String type, boolean inBaseline) {}

    private record RelationPlan(String sourceId, int sourceVersion, String targetId, String type, String key,
                                String name, String metadataJson) {}

    private record SeedConfig(String productCode, ConditionConfig config) {}

    View structure(CurrentUser actor, String baselineId) {
        String org = actor.orgId();
        String baseline = baselineId == null || baselineId.isBlank()
                ? data.baseline(org, false) : CoreData.resourceId(baselineId, "baselineId");
        if (baseline == null) return emptyView();
        List<Asset> categories = data.assetsOfTypes(org, baseline, List.of("PRODUCT_CATEGORY"), "");
        List<Asset> components = data.assetsOfTypes(org, baseline, List.of("PRODUCT_COMPONENT"), "");
        List<Asset> conditions = data.assetsOfTypes(org, baseline, List.of("PRODUCT_CONDITION"), "");
        List<Asset> infos = data.assetsOfTypes(org, baseline, List.of("PRODUCT_INFO"), "");
        List<StructureRelation> relations = structureRelations(org, baseline);
        return new View(baseline, categories, components, conditions, infos,
                relationsOf(relations, "USES_COMPONENT"), relationsOf(relations, "HAS_CONDITION"),
                relationsOf(relations, "HAS_INFO"), relationsOf(relations, "CONFIGURES_CONDITION"),
                stringList(seed().path("productOrder")));
    }

    private View emptyView() {
        return new View(null, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), stringList(seed().path("productOrder")));
    }

    @Transactional
    Modeling.Draft updateComposition(CurrentUser actor, String draftId, CompositionRequest request) {
        requireEditor(actor);
        if (request == null) throw error(HttpStatus.BAD_REQUEST, "缺少产品配置请求");
        Modeling.DraftRow draft = modeling.ownedDraft(actor, draftId);
        Modeling.checkRevision(draft, request.revision());
        requireDraftStatus(draft);
        if (!"PRODUCT".equals(draft.type())) {
            throw error(HttpStatus.UNPROCESSABLE_ENTITY, "产品结构配置只能写入基础产品草稿");
        }
        String org = actor.orgId();
        String baseline = data.baseline(org, false);
        View current = structure(actor, baseline);
        Map<String, Asset> componentById = byId(current.components());
        Map<String, Asset> conditionById = byId(current.conditions());
        Map<String, Asset> infoById = byId(current.infos());
        List<String> componentIds = uniqueIds(request.componentIds(), "componentIds");
        List<String> infoIds = uniqueIds(request.infoIds(), "infoIds");
        for (String id : componentIds) {
            Asset asset = componentById.get(id);
            if (asset == null || !"ACTIVE".equals(asset.status())) {
                throw error(HttpStatus.UNPROCESSABLE_ENTITY, "产品组件不在当前基线或不可用：" + id);
            }
        }
        for (String id : infoIds) {
            Asset asset = infoById.get(id);
            if (asset == null || !"ACTIVE".equals(asset.status())) {
                throw error(HttpStatus.UNPROCESSABLE_ENTITY, "产品信息定义不在当前基线或不可用：" + id);
            }
        }
        Map<String, String> conditionOwner = new HashMap<>();
        for (StructureRelation relation : current.componentConditions()) {
            conditionOwner.putIfAbsent(relation.targetId(), relation.sourceId());
        }
        Set<String> selectedComponents = Set.copyOf(componentIds);
        LinkedHashSet<String> configured = new LinkedHashSet<>();
        List<Relation> replacement = new ArrayList<>();
        for (String componentId : componentIds) {
            replacement.add(new Relation(componentId, "USES_COMPONENT", "uses_component", null, null, null, null));
        }
        for (String infoId : infoIds) {
            replacement.add(new Relation(infoId, "HAS_INFO", "has_info", null, null, null, null));
        }
        List<ConditionConfig> configs = request.conditions() == null ? List.of() : request.conditions();
        for (ConditionConfig config : configs) {
            if (config == null) throw error(HttpStatus.BAD_REQUEST, "产品条件配置不能为空");
            String conditionId = CoreData.resourceId(config.conditionId(), "conditionId");
            if (!configured.add(conditionId)) {
                throw error(HttpStatus.UNPROCESSABLE_ENTITY, "产品条件配置不能重复：" + conditionId);
            }
            Asset condition = conditionById.get(conditionId);
            if (condition == null || !"ACTIVE".equals(condition.status())) {
                throw error(HttpStatus.UNPROCESSABLE_ENTITY, "产品条件不在当前基线或不可用：" + conditionId);
            }
            if (!selectedComponents.contains(conditionOwner.get(conditionId))) {
                throw error(HttpStatus.UNPROCESSABLE_ENTITY,
                        "产品条件不属于已选产品组件：" + condition.name());
            }
            replacement.add(new Relation(conditionId, "CONFIGURES_CONDITION", "configures_condition", null, null, null,
                    configMetadata(config)));
        }
        List<Relation> kept = draft.relations().stream()
                .filter(relation -> !Set.of("USES_COMPONENT", "HAS_INFO", "CONFIGURES_CONDITION").contains(
                        RelationTypes.normalize(relation.type())))
                .toList();
        List<Relation> relations = new ArrayList<>(kept);
        relations.addAll(replacement);
        Modeling.Draft updated = modeling.edit(actor, draft.id(),
                new Modeling.EditDraft(draft.revision(), null, null, edits(relations), false));
        Map<String, Object> audit = new LinkedHashMap<>();
        audit.put("assetId", draft.assetId());
        audit.put("components", componentIds);
        audit.put("infos", infoIds);
        audit.put("conditions", new ArrayList<>(configured));
        data.audit(actor, "PRODUCT_COMPOSITION_UPDATED", "DRAFT", draft.id(), audit);
        return updated;
    }

    @Transactional
    Modeling.Draft updateComponentConditions(CurrentUser actor, String draftId, ComponentConditionsRequest request) {
        requireEditor(actor);
        if (request == null) throw error(HttpStatus.BAD_REQUEST, "缺少组件条件请求");
        Modeling.DraftRow draft = modeling.ownedDraft(actor, draftId);
        Modeling.checkRevision(draft, request.revision());
        requireDraftStatus(draft);
        if (!"PRODUCT_COMPONENT".equals(draft.type())) {
            throw error(HttpStatus.UNPROCESSABLE_ENTITY, "组件条件只能写入产品组件草稿");
        }
        String baseline = data.baseline(actor.orgId(), false);
        Map<String, Asset> conditionById = byId(
                data.assetsOfTypes(actor.orgId(), baseline, List.of("PRODUCT_CONDITION"), ""));
        List<String> conditionIds = uniqueIds(request.conditionIds(), "conditionIds");
        for (String id : conditionIds) {
            Asset condition = conditionById.get(id);
            if (condition == null || !"ACTIVE".equals(condition.status())) {
                throw error(HttpStatus.UNPROCESSABLE_ENTITY, "产品条件不在当前基线或不可用：" + id);
            }
        }
        List<Relation> relations = new ArrayList<>(draft.relations().stream()
                .filter(relation -> !"HAS_CONDITION".equals(RelationTypes.normalize(relation.type())))
                .toList());
        for (String id : conditionIds) {
            relations.add(new Relation(id, "HAS_CONDITION", "has_condition", null, null, null, null));
        }
        Modeling.Draft updated = modeling.edit(actor, draft.id(),
                new Modeling.EditDraft(draft.revision(), null, null, edits(relations), false));
        data.audit(actor, "COMPONENT_CONDITIONS_UPDATED", "DRAFT", draft.id(),
                Map.of("componentAssetId", draft.assetId(), "conditions", conditionIds));
        return updated;
    }

    @Transactional
    BootstrapResult bootstrap(CurrentUser actor, boolean dryRun) {
        if (!"ADMIN".equals(actor.role())) {
            throw error(HttpStatus.FORBIDDEN, "只有管理员可以初始化产品结构种子");
        }
        JsonNode seed = seed();
        String org = actor.orgId();
        String current = data.baseline(org, !dryRun);
        if (current == null) throw error(HttpStatus.CONFLICT, "当前机构没有可用的发布基线");
        List<Asset> products = data.assetsOfTypes(org, current, List.of("PRODUCT"), "");
        Map<String, Asset> productByCode = new LinkedHashMap<>();
        for (Asset product : products) productByCode.put(product.code(), product);
        List<String> productOrder = stringList(seed.path("productOrder"));
        List<String> missing = productOrder.stream().filter(code -> !productByCode.containsKey(code)).toList();
        if (!missing.isEmpty()) {
            throw error(HttpStatus.UNPROCESSABLE_ENTITY, "现有产品清单缺少种子产品：" + String.join("、", missing));
        }
        if (seed.path("productComponents").size() > 0) {
            for (var field : fields(seed.path("productComponents"))) {
                if (!productByCode.containsKey(field.getKey())) {
                    throw error(HttpStatus.UNPROCESSABLE_ENTITY, "产品组件种子引用了不存在的产品：" + field.getKey());
                }
            }
        }

        List<AssetPlan> plans = planAssets(seed);
        List<String> planCodes = plans.stream().map(AssetPlan::code).toList();
        Map<String, ExistingAsset> existing = existingAssets(org, planCodes);
        long existingCount = new LinkedHashSet<>(planCodes).stream().filter(existing::containsKey).count();
        if (existingCount > 0 && existingCount < planCodes.size()) {
            throw error(HttpStatus.CONFLICT, "产品结构资产只存在一部分，请先核对后再执行种子初始化");
        }
        for (AssetPlan plan : plans) {
            ExistingAsset found = existing.get(plan.code());
            if (found != null && (!found.type().equals(plan.type()) || !found.inBaseline())) {
                throw error(HttpStatus.CONFLICT, "产品结构资产编码已被占用或不在当前基线：" + plan.code());
            }
        }

        Map<String, String> assetIdBySeedId = new LinkedHashMap<>();
        Map<String, String> assetIdByCode = new LinkedHashMap<>();
        for (AssetPlan plan : plans) {
            ExistingAsset found = existing.get(plan.code());
            String id = found == null ? CoreData.id() : found.id();
            assetIdBySeedId.put(plan.seedId(), id);
            assetIdByCode.put(plan.code(), id);
        }
        Map<String, LinkedHashSet<String>> productComponents = componentSelections(seed);
        List<String> repairs = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<SeedConfig> configurations = migrateConditionConfigs(seed, productByCode, productComponents,
                productOrder, assetIdBySeedId, repairs, warnings);
        List<RelationPlan> relationPlans = relationPlans(seed, productOrder, productByCode, productComponents,
                configurations, assetIdBySeedId, assetIdByCode);

        boolean allExisting = existingCount == planCodes.size();
        if (allExisting) {
            View currentView = structure(actor, current);
            int treeCount = relationCount(org, current, "TREE_PARENT");
            return new BootstrapResult(dryRun, false, true, current, current,
                    currentView.categories().size() + currentView.components().size()
                            + currentView.conditions().size() + currentView.infos().size(),
                    currentView.categories().size(), currentView.components().size(),
                    currentView.conditions().size(), currentView.infos().size(), treeCount,
                    currentView.productComponents().size(), currentView.componentConditions().size(),
                    currentView.productInfos().size(), currentView.conditionConfigurations().size(),
                    treeCount + currentView.productComponents().size() + currentView.componentConditions().size()
                            + currentView.productInfos().size() + currentView.conditionConfigurations().size(),
                    repairs, warnings);
        }

        if (dryRun) {
            return bootstrapResult(true, false, false, current, current, plans, relationPlans, repairs, warnings);
        }
        String nextBaseline = CoreData.id();
        int sequence = 1 + data.jdbc.queryForObject(
                "SELECT sequence_number FROM eam_baseline WHERE org_id = ? AND id = ?",
                Integer.class, org, current);
        OffsetDateTime now = CoreData.now();
        data.jdbc.update("INSERT INTO eam_baseline (id, org_id, sequence_number, previous_id, created_at) VALUES (?, ?, ?, ?, ?)",
                nextBaseline, org, sequence, current, now);
        data.jdbc.update("""
                INSERT INTO eam_baseline_member (org_id, baseline_id, asset_id, version_number)
                SELECT org_id, ?, asset_id, version_number FROM eam_baseline_member
                WHERE org_id = ? AND baseline_id = ?
                """, nextBaseline, org, current);
        data.jdbc.update("""
                INSERT INTO eam_er_baseline_member (org_id, baseline_id, object_kind, object_id, version_no)
                SELECT org_id, ?, object_kind, object_id, version_no FROM eam_er_baseline_member
                WHERE org_id = ? AND baseline_id = ?
                """, nextBaseline, org, current);
        for (AssetPlan plan : plans) {
            String id = assetIdBySeedId.get(plan.seedId());
            data.jdbc.update("""
                    INSERT INTO eam_asset (id, org_id, domain, asset_type, code, current_version)
                    VALUES (?, ?, 'BUSINESS', ?, ?, 1)
                    """, id, org, plan.type(), plan.code());
            data.jdbc.update("""
                    INSERT INTO eam_asset_version (org_id, asset_id, version_number, asset_name, status, attributes_json, created_at)
                    VALUES (?, ?, 1, ?, 'ACTIVE', ?, ?)
                    """, org, id, plan.name(), data.encode(plan.attributes()), now);
            data.jdbc.update("""
                    INSERT INTO eam_baseline_member (org_id, baseline_id, asset_id, version_number)
                    VALUES (?, ?, ?, 1)
                    """, org, nextBaseline, id);
        }
        for (RelationPlan relation : relationPlans) {
            data.jdbc.update("""
                    INSERT INTO eam_relation_version (id, org_id, source_id, source_version, target_id, relation_type,
                        relation_key, relation_name, metadata_json)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, CoreData.id(), org, relation.sourceId(), relation.sourceVersion(), relation.targetId(), relation.type(),
                    relation.key(), relation.name(), relation.metadataJson());
        }
        data.jdbc.update("UPDATE eam_org_scope SET current_baseline_id = ? WHERE org_id = ?", nextBaseline, org);
        Map<String, Object> audit = new LinkedHashMap<>();
        audit.put("previousBaselineId", current);
        audit.put("baselineId", nextBaseline);
        audit.put("assets", plans.size());
        audit.put("relations", relationPlans.size());
        audit.put("repairs", repairs);
        audit.put("warnings", warnings);
        data.audit(actor, "PRODUCT_STRUCTURE_BOOTSTRAPPED", "BASELINE", nextBaseline, audit);
        return bootstrapResult(false, true, false, nextBaseline, current, plans, relationPlans, repairs, warnings);
    }

    private BootstrapResult bootstrapResult(boolean dryRun, boolean applied, boolean alreadyInitialized,
                                            String baselineId, String previousBaselineId, List<AssetPlan> plans,
                                            List<RelationPlan> relations, List<String> repairs, List<String> warnings) {
        int categories = (int) plans.stream().filter(item -> "PRODUCT_CATEGORY".equals(item.type())).count();
        int components = (int) plans.stream().filter(item -> "PRODUCT_COMPONENT".equals(item.type())).count();
        int conditions = (int) plans.stream().filter(item -> "PRODUCT_CONDITION".equals(item.type())).count();
        int infos = (int) plans.stream().filter(item -> "PRODUCT_INFO".equals(item.type())).count();
        int tree = (int) relations.stream().filter(item -> "TREE_PARENT".equals(item.type())).count();
        int productComponents = (int) relations.stream().filter(item -> "USES_COMPONENT".equals(item.type())).count();
        int componentConditions = (int) relations.stream().filter(item -> "HAS_CONDITION".equals(item.type())).count();
        int productInfos = (int) relations.stream().filter(item -> "HAS_INFO".equals(item.type())).count();
        int configs = (int) relations.stream().filter(item -> "CONFIGURES_CONDITION".equals(item.type())).count();
        return new BootstrapResult(dryRun, applied, alreadyInitialized, baselineId, previousBaselineId,
                plans.size(), categories, components, conditions, infos, tree, productComponents,
                componentConditions, productInfos, configs, relations.size(), repairs, warnings);
    }

    private List<AssetPlan> planAssets(JsonNode seed) {
        List<AssetPlan> plans = new ArrayList<>();
        int lineIndex = 0;
        for (JsonNode line : seed.path("lines")) {
            lineIndex++;
            ObjectNode attributes = data.json.createObjectNode();
            copyText(attributes, line, "purpose", "definition", "scope", "remarks");
            attributes.put("productTier", "产品线");
            attributes.put("productLine", line.path("name").asText());
            plans.add(new AssetPlan(String.format("PL-%03d", lineIndex), "PRODUCT_CATEGORY",
                    line.path("name").asText(), String.format("PL-%03d", lineIndex), attributes));
        }
        int groupIndex = 0;
        for (JsonNode group : seed.path("groups")) {
            groupIndex++;
            ObjectNode attributes = data.json.createObjectNode();
            copyText(attributes, group, "purpose", "definition", "scope", "remarks");
            attributes.put("productTier", "产品组");
            attributes.put("productLine", group.path("line").asText());
            attributes.put("productGroup", group.path("name").asText());
            plans.add(new AssetPlan(String.format("PG-%03d", groupIndex), "PRODUCT_CATEGORY",
                    group.path("name").asText(), String.format("PG-%03d", groupIndex), attributes));
        }
        for (JsonNode component : seed.path("components")) {
            String seedId = component.path("id").asText();
            ObjectNode attributes = data.json.createObjectNode();
            copyAllExcept(attributes, component, "id", "name");
            attributes.put("seedId", seedId);
            plans.add(new AssetPlan(seedId.toUpperCase(Locale.ROOT), "PRODUCT_COMPONENT",
                    component.path("name").asText(), seedId, attributes));
        }
        for (JsonNode condition : seed.path("conditions")) {
            String seedId = condition.path("id").asText();
            ObjectNode attributes = data.json.createObjectNode();
            copyAllExcept(attributes, condition, "id", "name", "componentId", "component");
            attributes.put("seedId", seedId);
            plans.add(new AssetPlan(seedId.toUpperCase(Locale.ROOT), "PRODUCT_CONDITION",
                    condition.path("name").asText(), seedId, attributes));
        }
        for (JsonNode info : seed.path("infos")) {
            String seedId = info.path("id").asText();
            ObjectNode attributes = data.json.createObjectNode();
            copyAllExcept(attributes, info, "id", "name", "type");
            attributes.put("seedId", seedId);
            attributes.put("infoType", info.path("type").asText());
            plans.add(new AssetPlan(seedId.toUpperCase(Locale.ROOT), "PRODUCT_INFO",
                    info.path("name").asText(), seedId, attributes));
        }
        return plans;
    }

    private Map<String, ExistingAsset> existingAssets(String org, List<String> codes) {
        if (codes.isEmpty()) return Map.of();
        String marks = String.join(",", java.util.Collections.nCopies(codes.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(org);
        args.addAll(codes);
        Map<String, ExistingAsset> result = new HashMap<>();
        data.jdbc.query("""
                SELECT a.code, a.id, a.asset_type,
                    CASE WHEN m.asset_id IS NULL THEN FALSE ELSE TRUE END AS in_baseline
                FROM eam_asset a
                LEFT JOIN eam_baseline_member m ON m.org_id = a.org_id AND m.asset_id = a.id
                    AND m.baseline_id = (SELECT current_baseline_id FROM eam_org_scope WHERE org_id = a.org_id)
                WHERE a.org_id = ? AND a.domain = 'BUSINESS' AND a.code IN (""" + marks + ")",
                rs -> {
                    result.put(rs.getString(1), new ExistingAsset(rs.getString(2), rs.getString(3), rs.getBoolean(4)));
                }, args.toArray());
        return result;
    }

    private List<StructureRelation> structureRelations(String org, String baseline) {
        List<StructureRelation> result = data.jdbc.query("""
                SELECT r.id, r.source_id, sa.code, sv.asset_name, r.target_id, ta.code, tv.asset_name,
                    r.relation_type, r.relation_key, r.metadata_json
                FROM eam_relation_version r
                JOIN eam_baseline_member sm ON sm.org_id = r.org_id AND sm.baseline_id = ?
                    AND sm.asset_id = r.source_id AND sm.version_number = r.source_version
                JOIN eam_baseline_member tm ON tm.org_id = r.org_id AND tm.baseline_id = ?
                    AND tm.asset_id = r.target_id
                JOIN eam_asset sa ON sa.org_id = r.org_id AND sa.id = r.source_id
                JOIN eam_asset_version sv ON sv.org_id = r.org_id AND sv.asset_id = r.source_id
                    AND sv.version_number = r.source_version
                JOIN eam_asset ta ON ta.org_id = r.org_id AND ta.id = r.target_id
                JOIN eam_asset_version tv ON tv.org_id = r.org_id AND tv.asset_id = r.target_id
                    AND tv.version_number = tm.version_number
                WHERE r.org_id = ? AND r.relation_type IN ('USES_COMPONENT','HAS_CONDITION','HAS_INFO','CONFIGURES_CONDITION')
                ORDER BY r.relation_type, sa.code, ta.code, r.id
                """, (rs, row) -> new StructureRelation(rs.getString("id"), rs.getString("source_id"),
                rs.getString(3), rs.getString(4), rs.getString("target_id"), rs.getString(6), rs.getString(7),
                rs.getString("relation_type"), rs.getString("relation_key"),
                rs.getString("metadata_json") == null ? null : data.node(rs.getString("metadata_json"))),
                baseline, baseline, org);
        return result;
    }

    private static List<StructureRelation> relationsOf(List<StructureRelation> relations, String type) {
        return relations.stream().filter(item -> type.equals(item.type())).toList();
    }

    private Map<String, LinkedHashSet<String>> componentSelections(JsonNode seed) {
        Map<String, LinkedHashSet<String>> result = new LinkedHashMap<>();
        for (var field : fields(seed.path("productComponents"))) {
            result.put(field.getKey(), new LinkedHashSet<>(stringList(field.getValue())));
        }
        return result;
    }

    private List<SeedConfig> migrateConditionConfigs(JsonNode seed, Map<String, Asset> products,
                                                     Map<String, LinkedHashSet<String>> productComponents,
                                                     List<String> productOrder, Map<String, String> assetIdBySeedId,
                                                     List<String> repairs,
                                                     List<String> warnings) {
        Map<String, JsonNode> conditionByName = new LinkedHashMap<>();
        for (JsonNode condition : seed.path("conditions")) conditionByName.put(condition.path("name").asText(), condition);
        Map<String, Set<String>> allowed = new HashMap<>();
        for (var field : fields(seed.path("componentConditions"))) {
            allowed.put(field.getKey(), new HashSet<>(stringList(field.getValue())));
        }
        LinkedHashMap<String, SeedConfig> configs = new LinkedHashMap<>();
        for (String code : productOrder) {
            Asset product = products.get(code);
            if (product == null) continue;
            LinkedHashSet<String> selected = productComponents.computeIfAbsent(code, key -> new LinkedHashSet<>());
            Set<String> allowedConditions = new HashSet<>();
            for (String component : selected) allowedConditions.addAll(allowed.getOrDefault(component, Set.of()));
            Matcher matcher = REMARK_TOKEN.matcher(String.valueOf(product.attributes().path("remarks").asText("")));
            while (matcher.find()) {
                String token = matcher.group(1).replaceAll("[「」『』【】\\s]", "");
                if (token.isBlank()) continue;
                JsonNode condition = conditionByName.get(CONDITION_ALIASES.getOrDefault(token, token));
                if (condition == null) {
                    warnings.add("产品 " + code + " 备注条件「" + token + "」未找到对应产品条件定义");
                    continue;
                }
                String conditionId = condition.path("id").asText();
                String componentId = condition.path("componentId").asText();
                if (!allowedConditions.contains(conditionId)) {
                    selected.add(componentId);
                    allowedConditions.addAll(allowed.getOrDefault(componentId, Set.of()));
                    repairs.add("补全产品组件：产品 " + code + "（" + product.name() + "）增加组件「"
                            + condition.path("component").asText() + "」，因为备注条件「" + token + "」属于该组件");
                }
                String key = code + "|" + conditionId;
                if (!configs.containsKey(key)) {
                    configs.put(key, new SeedConfig(code, new ConditionConfig(
                            assetIdBySeedId.get(conditionId), "", false, false, "legacy_remarks", token)));
                }
            }
        }
        return new ArrayList<>(configs.values());
    }

    private List<RelationPlan> relationPlans(JsonNode seed, List<String> productOrder, Map<String, Asset> products,
                                              Map<String, LinkedHashSet<String>> productComponents,
                                              List<SeedConfig> configurations,
                                              Map<String, String> assetIdBySeedId, Map<String, String> assetIdByCode) {
        Map<String, String> lineCodeByName = new LinkedHashMap<>();
        Map<String, String> groupCodeByName = new LinkedHashMap<>();
        int lineIndex = 0;
        for (JsonNode line : seed.path("lines")) {
            lineIndex++;
            lineCodeByName.put(line.path("name").asText(), String.format("PL-%03d", lineIndex));
        }
        int groupIndex = 0;
        for (JsonNode group : seed.path("groups")) {
            groupIndex++;
            groupCodeByName.put(group.path("name").asText(), String.format("PG-%03d", groupIndex));
        }
        Map<String, String> groupLine = new HashMap<>();
        for (JsonNode group : seed.path("groups")) {
            groupLine.put(group.path("name").asText(), lineCodeByName.get(group.path("line").asText()));
        }
        List<RelationPlan> result = new ArrayList<>();
        for (String groupName : groupCodeByName.keySet()) {
            if (groupLine.get(groupName) != null) {
                result.add(new RelationPlan(assetIdByCode.get(groupCodeByName.get(groupName)), 1,
                        assetIdByCode.get(groupLine.get(groupName)), "TREE_PARENT", "tree_parent", "目录上级", null));
            }
        }
        for (String code : productOrder) {
            Asset product = products.get(code);
            if (product == null) continue;
            String line = product.attributes().path("productLine").asText("");
            String group = product.attributes().path("productGroup").asText(
                    product.attributes().path("parentName").asText(""));
            String groupCode = groupCodeByName.get(group);
            if (groupCode == null || !lineCodeByName.containsKey(line)) {
                throw error(HttpStatus.UNPROCESSABLE_ENTITY,
                        "产品 " + code + " 的产品线/产品组不在种子分类中：" + line + " / " + group);
            }
            result.add(new RelationPlan(product.id(), product.version(), assetIdByCode.get(groupCode), "TREE_PARENT",
                    "tree_parent", "目录上级", null));
        }
        for (String code : productOrder) {
            LinkedHashSet<String> selected = productComponents.getOrDefault(code, new LinkedHashSet<>());
            for (String componentSeedId : selected) {
                String target = assetIdBySeedId.get(componentSeedId);
                if (target == null) {
                    throw error(HttpStatus.UNPROCESSABLE_ENTITY, "产品组件种子引用不存在：" + componentSeedId);
                }
                result.add(new RelationPlan(products.get(code).id(), products.get(code).version(), target, "USES_COMPONENT",
                        "uses_component", "使用产品组件", null));
            }
        }
        for (var field : fields(seed.path("componentConditions"))) {
            String source = assetIdBySeedId.get(field.getKey());
            if (source == null) {
                throw error(HttpStatus.UNPROCESSABLE_ENTITY, "组件条件种子引用不存在的组件：" + field.getKey());
            }
            for (String conditionSeedId : stringList(field.getValue())) {
                String target = assetIdBySeedId.get(conditionSeedId);
                if (target == null) {
                    throw error(HttpStatus.UNPROCESSABLE_ENTITY, "组件条件种子引用不存在的条件：" + conditionSeedId);
                }
                result.add(new RelationPlan(source, 1, target, "HAS_CONDITION", "has_condition", "包含产品条件", null));
            }
        }
        for (var field : fields(seed.path("productInfos"))) {
            String source = products.get(field.getKey()) == null ? null : products.get(field.getKey()).id();
            if (source == null) {
                throw error(HttpStatus.UNPROCESSABLE_ENTITY, "产品信息种子引用不存在的产品：" + field.getKey());
            }
            for (String infoSeedId : stringList(field.getValue())) {
                String target = assetIdBySeedId.get(infoSeedId);
                if (target == null) {
                    throw error(HttpStatus.UNPROCESSABLE_ENTITY, "产品信息种子引用不存在的定义：" + infoSeedId);
                }
                result.add(new RelationPlan(source, products.get(field.getKey()).version(), target, "HAS_INFO",
                        "has_info", "配置产品信息", null));
            }
        }
        for (SeedConfig seeded : configurations) {
            Asset product = products.get(seeded.productCode());
            if (product == null) continue;
            result.add(new RelationPlan(product.id(), product.version(), seeded.config().conditionId(), "CONFIGURES_CONDITION",
                    "configures_condition", "实例化产品条件", configMetadata(seeded.config())));
        }
        return result;
    }

    private String configMetadata(ConditionConfig config) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("value", config.value() == null ? "" : config.value().strip());
        metadata.put("override", Boolean.TRUE.equals(config.override()));
        metadata.put("required", Boolean.TRUE.equals(config.required()));
        metadata.put("source", config.source() == null || config.source().isBlank() ? "manual" : config.source().strip());
        if (config.remark() != null && !config.remark().isBlank()) metadata.put("remark", config.remark().strip());
        return data.encode(metadata);
    }

    private static List<Modeling.EditRelation> edits(List<Relation> relations) {
        return relations.stream().map(item -> new Modeling.EditRelation(null, item.targetId(), item.type(),
                item.relationKey(), item.sourceRelationId(), item.name(), item.rawType(), item.metadataJson())).toList();
    }

    private static List<String> uniqueIds(List<String> values, String field) {
        if (values == null) return List.of();
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String value : values) {
            String id = CoreData.resourceId(value, field);
            if (!result.add(id)) throw error(HttpStatus.UNPROCESSABLE_ENTITY, field + " 不能包含重复资产：" + id);
        }
        return List.copyOf(result);
    }

    private static void requireEditor(CurrentUser actor) {
        if (!Set.of("ADMIN", "DESIGNER").contains(actor.role())) {
            throw error(HttpStatus.FORBIDDEN, "当前角色不能修改产品结构");
        }
    }

    private static void requireDraftStatus(Modeling.DraftRow draft) {
        if (!"DRAFT".equals(draft.status())) {
            throw error(HttpStatus.CONFLICT, "只有草稿状态的产品结构可以修改");
        }
    }

    private static Map<String, Asset> byId(List<Asset> assets) {
        Map<String, Asset> result = new HashMap<>();
        for (Asset asset : assets) result.put(asset.id(), asset);
        return result;
    }

    private int relationCount(String org, String baseline, String type) {
        return data.jdbc.queryForObject("""
                SELECT COUNT(*) FROM eam_relation_version r
                JOIN eam_baseline_member sm ON sm.org_id = r.org_id AND sm.baseline_id = ?
                    AND sm.asset_id = r.source_id AND sm.version_number = r.source_version
                JOIN eam_baseline_member tm ON tm.org_id = r.org_id AND tm.baseline_id = ?
                    AND tm.asset_id = r.target_id
                WHERE r.org_id = ? AND r.relation_type = ?
                """, Integer.class, baseline, baseline, org, type);
    }

    private static void copyText(ObjectNode target, JsonNode source, String... fields) {
        for (String field : fields) if (source.hasNonNull(field)) target.put(field, source.get(field).asText());
    }

    private static void copyAllExcept(ObjectNode target, JsonNode source, String... excluded) {
        Set<String> skip = Set.of(excluded);
        for (var field : fields(source)) {
            if (!skip.contains(field.getKey())) target.set(field.getKey(), field.getValue().deepCopy());
        }
    }

    private static List<String> stringList(JsonNode array) {
        if (array == null || !array.isArray()) return List.of();
        List<String> values = new ArrayList<>();
        for (JsonNode value : array) values.add(value.asText());
        return List.copyOf(values);
    }

    private static List<Map.Entry<String, JsonNode>> fields(JsonNode object) {
        List<Map.Entry<String, JsonNode>> result = new ArrayList<>();
        if (object == null || !object.isObject()) return result;
        var iterator = object.fields();
        while (iterator.hasNext()) result.add(iterator.next());
        return result;
    }

    private JsonNode seed() {
        if (seedCache == null) {
            synchronized (this) {
                if (seedCache == null) {
                    try (var input = new ClassPathResource("product-structure-seed.json").getInputStream()) {
                        seedCache = data.json.readTree(input);
                    } catch (IOException exception) {
                        throw new IllegalStateException("Could not read product structure seed", exception);
                    }
                }
            }
        }
        return seedCache;
    }
}
