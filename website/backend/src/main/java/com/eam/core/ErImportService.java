package com.eam.core;

import com.fasterxml.jackson.databind.SerializationFeature;

import static com.eam.core.CoreData.error;
import static com.eam.core.CoreData.id;
import static com.eam.core.CoreData.now;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.FORBIDDEN;
import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.http.HttpStatus.PRECONDITION_FAILED;
import static org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY;

import com.eam.core.CoreData.Asset;
import com.eam.security.Access.CurrentUser;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import jakarta.annotation.PreDestroy;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
class ErImportService {
    private static final Pattern CARD = Pattern.compile("[①②③④⑤⑥⑦⑧⑨⑩⑪⑫⑬⑭⑮⑯⑰⑱⑲⑳]");
    private static final Pattern CARDINALITY = Pattern.compile("(?i)\\b(1\\s*[:：]\\s*[Nn]|[Nn]\\s*[:：]\\s*1|1\\s*[:：]\\s*1|[Nn]\\s*[:：]\\s*[Mm])\\b");
    private static final long MAX_MEMBER = 64L * 1024 * 1024;

    private final CoreData data;
    private final JdbcTemplate jdbc;
    private final ErParser parser;
    private final Path root;
    private final ExecutorService executor = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "er-import-worker");
        thread.setDaemon(true);
        return thread;
    });

    ErImportService(CoreData data, ErParser parser, @Value("${eam.import-dir:}") String directory) {
        this.data = data;
        this.jdbc = data.jdbc;
        this.parser = parser;
        this.root = resolveRoot(directory, "er");
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    private static Path resolveRoot(String configured, String sub) {
        Path base = configured == null || configured.isBlank() ? Path.of("./data/imports") : Path.of(configured);
        Path preferred = base.toAbsolutePath().normalize().resolve(sub);
        try {
            Files.createDirectories(preferred);
            if (Files.isWritable(preferred)) return preferred;
        } catch (IOException ignored) {
        }
        Path fallback = Path.of(System.getProperty("java.io.tmpdir"), "eam-imports", sub).toAbsolutePath().normalize();
        try {
            Files.createDirectories(fallback);
        } catch (IOException ignored) {
        }
        return fallback;
    }

    record Batch(String id, String orgId, String sourceSet, String packageVersion, String reason, String mode,
                 String creatorId, String baseBaselineId, String state, String phase, int revision, String packageHash,
                 int fileCount, int pageCount, int cardCount, int fieldCount, int edgeCount, int issueCount,
                 int errorCount, String statsJson, String snapshotJson, String snapshotDigest, int roundNumber,
                 String publishedBaselineId, String errorMessage, OffsetDateTime createdAt, OffsetDateTime updatedAt) {}

    Batch batch(String org, String id) {
        return CoreData.one(jdbc.query("SELECT * FROM eam_er_import WHERE org_id = ? AND id = ?", this::batchRow, org, id), "ER导入批次");
    }

    private Batch batchRow(ResultSet rs, int row) throws SQLException {
        return new Batch(rs.getString("id"), rs.getString("org_id"), rs.getString("source_set"), rs.getString("package_version"),
                rs.getString("reason"), rs.getString("mode"), rs.getString("creator_id"), rs.getString("base_baseline_id"),
                rs.getString("state"), rs.getString("phase"), rs.getInt("revision"), rs.getString("package_hash"),
                rs.getInt("file_count"), rs.getInt("page_count"), rs.getInt("card_count"), rs.getInt("field_count"),
                rs.getInt("edge_count"), rs.getInt("issue_count"), rs.getInt("error_count"), rs.getString("stats_json"),
                rs.getString("snapshot_json"), rs.getString("snapshot_digest"), rs.getInt("round_number"),
                rs.getString("published_baseline_id"), rs.getString("error_message"),
                rs.getObject("created_at", OffsetDateTime.class), rs.getObject("updated_at", OffsetDateTime.class));
    }

    Map<String, Object> view(Batch batch) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", batch.id());
        map.put("orgId", batch.orgId());
        map.put("sourceSet", batch.sourceSet());
        map.put("packageVersion", batch.packageVersion());
        map.put("reason", batch.reason());
        map.put("mode", batch.mode());
        map.put("creatorId", batch.creatorId());
        map.put("baseBaselineId", batch.baseBaselineId());
        map.put("state", batch.state());
        map.put("phase", batch.phase());
        map.put("revision", batch.revision());
        map.put("packageHash", batch.packageHash());
        map.put("fileCount", batch.fileCount());
        map.put("pageCount", batch.pageCount());
        map.put("cardCount", batch.cardCount());
        map.put("fieldCount", batch.fieldCount());
        map.put("edgeCount", batch.edgeCount());
        map.put("issueCount", batch.issueCount());
        map.put("errorCount", batch.errorCount());
        map.put("publishedBaselineId", batch.publishedBaselineId());
        map.put("errorMessage", batch.errorMessage());
        map.put("roundNumber", batch.roundNumber());
        map.put("snapshotDigest", batch.snapshotDigest());
        map.put("stats", batch.statsJson() == null ? Map.of() : data.decode(batch.statsJson(), Map.class));
        map.put("createdAt", batch.createdAt());
        map.put("updatedAt", batch.updatedAt());
        return map;
    }

    List<Map<String, Object>> batches(CurrentUser actor, int limit) {
        return jdbc.query("SELECT * FROM eam_er_import WHERE org_id = ? ORDER BY created_at DESC, id LIMIT ?",
                (rs, row) -> view(batchRow(rs, row)), actor.orgId(), Math.max(1, Math.min(limit, 100)));
    }

    Map<String, Object> detail(CurrentUser actor, String batchId) {
        return view(batch(actor.orgId(), batchId));
    }

    public Map<String, Object> create(CurrentUser actor, MultipartFile[] files, String sourceSet, String packageVersion,
                                      String topic, String reason, String baseBaselineId, String mode) {
        if (files == null || files.length == 0) throw error(BAD_REQUEST, "至少上传一个 .drawio、ZIP 或 7Z 文件");
        String org = actor.orgId();
        String current = data.baseline(org, true);
        if (baseBaselineId != null && !baseBaselineId.isBlank() && !baseBaselineId.equals(current)) {
            throw error(CONFLICT, "参考基线已变化，请刷新后重新开始导入");
        }
        String batchId = id();
        String cleanMode = mode == null || mode.isBlank() ? "ER_INCREMENTAL" : mode.strip().toUpperCase(Locale.ROOT);
        if (!List.of("ER_INCREMENTAL", "MANUAL").contains(cleanMode)) throw error(BAD_REQUEST, "不支持的 ER 导入模式");
        String set = sourceSet == null || sourceSet.isBlank() ? "实体ER图" : sourceSet.strip();
        String version = packageVersion == null || packageVersion.isBlank() ? "未标注版本" : packageVersion.strip();
        String why = reason == null || reason.isBlank() ? "实体ER图增量导入" : reason.strip();
        jdbc.update("""
                INSERT INTO eam_er_import (id, org_id, source_set, package_version, reason, mode, creator_id, base_baseline_id,
                    state, phase, revision, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PROCESSING', 'UPLOAD', 1, ?, ?)
                """, batchId, org, set, version, why, cleanMode, actor.id(), current, now(), now());
        for (MultipartFile file : files) {
            if (file == null || file.isEmpty()) continue;
            String name = cleanName(file.getOriginalFilename());
            byte[] bytes;
            try {
                bytes = file.getBytes();
            } catch (IOException ex) {
                throw error(BAD_REQUEST, "上传文件读取失败：" + ex.getMessage());
            }
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".zip")) {
                expandZip(org, batchId, bytes);
            } else if (lower.endsWith(".7z")) {
                expand7z(org, batchId, bytes, name);
            } else {
                registerFile(org, batchId, name, name, bytes);
            }
        }
        int count = jdbc.queryForObject("SELECT COUNT(*) FROM eam_er_file WHERE org_id = ? AND batch_id = ?", Integer.class, org, batchId);
        if (count == 0) throw error(BAD_REQUEST, "上传内容中没有可识别的 Draw.io 文件");
        jdbc.update("UPDATE eam_er_import SET file_count = ?, phase = 'PARSE', updated_at = ? WHERE id = ?", count, now(), batchId);
        executor.submit(() -> runBatch(batchId));
        return detail(actor, batchId);
    }

    private static String cleanName(String name) {
        String base = name == null ? "upload.drawio" : name.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        base = base.replace("\u0000", "").replace("..", "_");
        return base.isBlank() ? "upload.drawio" : base;
    }

    private static boolean junk(String name) {
        String lower = name.replace('\\', '/').toLowerCase(Locale.ROOT);
        return lower.startsWith("__macosx/") || lower.endsWith(".ds_store") || lower.endsWith("thumbs.db")
                || lower.contains("/._") || lower.startsWith("._") || lower.endsWith("/");
    }

    private void expandZip(String org, String batchId, byte[] archive) {
        try (ZipInputStream zip = new ZipInputStream(new java.io.ByteArrayInputStream(archive), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName().replace('\\', '/');
                if (entry.isDirectory() || junk(name) || unsafePath(name)) continue;
                if (entry.getSize() > MAX_MEMBER) throw new IOException("压缩包条目超过大小限制：" + name);
                byte[] bytes = readLimited(zip, MAX_MEMBER);
                if (isErFile(name)) registerFile(org, batchId, name, cleanName(name), bytes);
                else registerIgnored(org, batchId, name, bytes, "不是 Draw.io/XML，已留存原件");
            }
        } catch (IOException ex) {
            throw error(BAD_REQUEST, "ZIP 解析失败：" + ex.getMessage());
        }
    }

    private void expand7z(String org, String batchId, byte[] archive, String archiveName) {
        Path tmp = root.resolve("tmp-" + UUID.randomUUID() + ".7z");
        try {
            Files.createDirectories(tmp.getParent());
            Files.write(tmp, archive);
            SevenZFile seven = SevenZFile.builder().setFile(tmp.toFile()).get();
            try (seven) {
                SevenZArchiveEntry entry;
                while ((entry = seven.getNextEntry()) != null) {
                    String name = entry.getName().replace('\\', '/');
                    if (entry.isDirectory() || junk(name) || unsafePath(name)) continue;
                    if (entry.getSize() > MAX_MEMBER) throw new IOException("压缩包条目超过大小限制：" + name);
                    byte[] bytes = readLimitedSevenZ(seven, MAX_MEMBER);
                    if (isErFile(name)) registerFile(org, batchId, name, cleanName(name), bytes);
                    else registerIgnored(org, batchId, name, bytes, "不是 Draw.io/XML，已留存原件");
                }
            }
        } catch (IOException ex) {
            throw error(BAD_REQUEST, "7Z 解析失败：" + ex.getMessage());
        } finally {
            try { Files.deleteIfExists(tmp); } catch (IOException ignored) {}
        }
    }

    private static boolean unsafePath(String name) {
        return name.startsWith("/") || name.contains("../") || name.contains("/..") || name.matches("^[A-Za-z]:.*");
    }

    private static boolean isErFile(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".drawio") || lower.endsWith(".xml");
    }

    private static byte[] readLimited(InputStream input, long limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = input.read(buffer)) >= 0) {
            total += read;
            if (total > limit) throw new IOException("解压内容超过大小限制");
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static byte[] readLimitedSevenZ(SevenZFile seven, long limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = seven.read(buffer, 0, buffer.length)) >= 0) {
            if (read == 0) break;
            total += read;
            if (total > limit) throw new IOException("解压内容超过大小限制");
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private void registerFile(String org, String batchId, String relative, String fileName, byte[] bytes) {
        saveFile(org, batchId, relative, fileName, bytes, "PENDING", null);
    }

    private void registerIgnored(String org, String batchId, String relative, byte[] bytes, String message) {
        saveFile(org, batchId, relative, cleanName(relative), bytes, "IGNORED", message);
    }

    private void saveFile(String org, String batchId, String relative, String fileName, byte[] bytes, String state, String message) {
        String fileId = id();
        String digest = sha256(bytes);
        String storageKey = org + "/" + batchId + "/files/" + fileId;
        Path target = root.resolve(storageKey).normalize();
        if (!target.startsWith(root)) throw error(BAD_REQUEST, "非法存储路径");
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, bytes);
        } catch (IOException ex) {
            throw error(BAD_REQUEST, "原件持久化失败：" + ex.getMessage());
        }
        String topic = relative.contains("/") ? ErParser.topicFromName(relative) : null;
        jdbc.update("""
                INSERT INTO eam_er_file (id, org_id, batch_id, relative_path, file_name, sha256, size_bytes, storage_key, topic, state, error_message, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, fileId, org, batchId, relative, fileName, digest, (long) bytes.length, storageKey, topic, state, message, now());
    }

    private void runBatch(String batchId) {
        try {
            Batch batch = jdbc.query("SELECT * FROM eam_er_import WHERE id = ?", this::batchRow, batchId).stream().findFirst().orElseThrow();
            processBatch(batch);
        } catch (Throwable failure) {
            String message = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
            jdbc.update("UPDATE eam_er_import SET state = 'FAILED', phase = 'PARSE', error_message = ?, updated_at = ? WHERE id = ?",
                    truncate(message, 1900), now(), batchId);
        }
    }

    private void processBatch(Batch batch) {
        String org = batch.orgId();
        String baseline = batch.baseBaselineId();
        List<Map<String, Object>> fileRows = jdbc.queryForList("SELECT * FROM eam_er_file WHERE org_id = ? AND batch_id = ? ORDER BY relative_path, id", org, batch.id());
        List<Map<String, Object>> diagrams = new ArrayList<>();
        List<String> parseIssues = new ArrayList<>();
        int fileCount = 0, pageCount = 0, cardCount = 0, fieldCount = 0, edgeCount = 0;
        for (Map<String, Object> file : fileRows) {
            if (!"PENDING".equals(file.get("state"))) continue;
            String state = "PARSED";
            String error = null;
            try {
                Path path = root.resolve(String.valueOf(file.get("storage_key"))).normalize();
                if (!path.startsWith(root) || !Files.exists(path)) throw new IOException("原件文件不可用");
                byte[] bytes = Files.readAllBytes(path);
                if (!sha256(bytes).equals(String.valueOf(file.get("sha256")))) throw new IOException("原件摘要校验失败");
                Map<String, Object> doc = parser.parse(bytes, String.valueOf(file.get("file_name")), null);
                doc.put("sourceFileName", file.get("file_name"));
                doc.put("sourceSha256", file.get("sha256"));
                doc.put("relativePath", file.get("relative_path"));
                doc.put("fileId", file.get("id"));
                fileCount++;
                for (Object rawPage : (List<?>) doc.get("pages")) {
                    Map<String, Object> page = castMap(rawPage);
                    page.put("topic", doc.get("topic"));
                    pageCount++;
                    Map<String, Object> stats = castMap(page.get("stats"));
                    cardCount += number(stats.get("cards"));
                    fieldCount += number(stats.get("fields"));
                    edgeCount += number(stats.get("edges"));
                }
                diagrams.add(doc);
            } catch (Exception ex) {
                state = "FAILED";
                error = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                parseIssues.add("ER15|" + file.get("file_name") + "|" + error);
            }
            jdbc.update("UPDATE eam_er_file SET state = ?, error_message = ?, topic = ? WHERE id = ?", state, truncate(error, 1900), state.equals("PARSED") ? extractTopic(diagrams, String.valueOf(file.get("id"))) : null, file.get("id"));
        }

        // New in-memory candidates and issues are built deterministically, then persisted.
        List<Map<String, Object>> candidates = new ArrayList<>();
        List<Map<String, Object>> issues = new ArrayList<>();
        List<Asset> assets = baseline == null ? List.of() : data.assets(org, baseline, "");
        Map<String, List<Asset>> byName = new HashMap<>();
        Map<String, Asset> assetById = new LinkedHashMap<>();
        for (Asset asset : assets) {
            assetById.put(asset.id(), asset);
            if ("BUSINESS_OBJECT".equals(asset.type()) || "ENTITY".equals(asset.type())) {
                byName.computeIfAbsent(asset.type() + "|" + ErParser.norm(asset.name()), key -> new ArrayList<>()).add(asset);
            }
        }
        Map<String, String> rules = new HashMap<>();
        jdbc.query("SELECT kind, source_key, target_id FROM eam_er_mapping_rule WHERE org_id = ? AND source_set = ?",
                (RowCallbackHandler) rs -> rules.put(rs.getString("kind") + "|" + rs.getString("source_key"), rs.getString("target_id")), org, batch.sourceSet());
        Map<String, Map<String, Object>> existingEr = loadExistingEr(org, baseline);
        Map<String, Map<String, Object>> existingRelations = loadExistingRelations(org, baseline);

        // Entity groups and merged fields.
        Map<String, Map<String, Object>> groups = new LinkedHashMap<>();
        Map<String, String> titleByNorm = new LinkedHashMap<>();
        for (Map<String, Object> doc : diagrams) {
            for (Object rawPage : (List<?>) doc.get("pages")) {
                Map<String, Object> page = castMap(rawPage);
                String topic = String.valueOf(doc.get("topic"));
                for (Object rawCard : (List<?>) page.get("cards")) {
                    Map<String, Object> card = castMap(rawCard);
                    String title = String.valueOf(card.get("title"));
                    String norm = ErParser.norm(title);
                    titleByNorm.put(norm, title);
                    Map<String, Object> group = groups.computeIfAbsent(norm, key -> {
                        Map<String, Object> value = new LinkedHashMap<>();
                        value.put("norm", key);
                        value.put("title", title);
                        value.put("occurrences", new ArrayList<Map<String, Object>>());
                        value.put("fields", new LinkedHashMap<String, Map<String, Object>>());
                        value.put("fieldSignatures", new LinkedHashSet<String>());
                        value.put("pkSignatures", new LinkedHashSet<String>());
                        value.put("core", false);
                        return value;
                    });
                    if (Boolean.TRUE.equals(card.get("core"))) group.put("core", true);
                    ((List<Map<String, Object>>) group.get("occurrences")).add(Map.of("fileId", doc.get("fileId"),
                            "diagramKey", topicKey(doc), "pageNo", page.get("pageNo"), "cardKey", card.get("key"),
                            "topic", topic, "card", card));
                    List<String> names = new ArrayList<>(), pks = new ArrayList<>();
                    for (Object rawField : (List<?>) card.get("fields")) {
                        Map<String, Object> field = castMap(rawField);
                        String name = String.valueOf(field.get("name"));
                        names.add(name);
                        if (Boolean.TRUE.equals(field.get("pk"))) pks.add(name);
                        String fieldNorm = ErParser.norm(name);
                        Map<String, Object> merged = ((Map<String, Map<String, Object>>) group.get("fields")).computeIfAbsent(fieldNorm, key -> {
                            Map<String, Object> value = new LinkedHashMap<>();
                            value.put("name", name);
                            value.put("ordinal", field.get("ordinal"));
                            value.put("pk", false);
                            value.put("fk", false);
                            value.put("type", null);
                            value.put("definition", null);
                            value.put("occurrences", new ArrayList<Map<String, Object>>());
                            return value;
                        });
                        if (Boolean.TRUE.equals(field.get("pk"))) merged.put("pk", true);
                        if (Boolean.TRUE.equals(field.get("fk"))) merged.put("fk", true);
                        ((List<Map<String, Object>>) merged.get("occurrences")).add(Map.of("diagramKey", topicKey(doc), "pageNo", page.get("pageNo"),
                                "cardKey", card.get("key"), "line", field.get("ordinal"), "raw", field.get("raw")));
                    }
                    ((Set<String>) group.get("fieldSignatures")).add(String.join("|", names));
                    ((Set<String>) group.get("pkSignatures")).add(String.join("|", pks));
                }
            }
        }

        // Build PK index for FK inference.
        Map<String, List<String>> pkIndex = new HashMap<>();
        for (var entry : groups.entrySet()) {
            Map<String, Object> group = entry.getValue();
            for (Object rawField : ((Map<String, Map<String, Object>>) group.get("fields")).values()) {
                Map<String, Object> field = castMap(rawField);
                if (Boolean.TRUE.equals(field.get("pk"))) pkIndex.computeIfAbsent(ErParser.norm(String.valueOf(field.get("name"))), key -> new ArrayList<>()).add(entry.getKey());
            }
        }

        Map<String, String> entityTargetId = new LinkedHashMap<>();
        Map<String, String> entityAction = new LinkedHashMap<>();
        Map<String, String> codeByTarget = new HashMap<>();
        Set<String> usedCodes = new HashSet<>();
        for (Asset asset : assets) usedCodes.add(asset.domain() + "|" + asset.code().toUpperCase(Locale.ROOT));
        for (var entry : groups.entrySet()) {
            String norm = entry.getKey();
            Map<String, Object> group = entry.getValue();
            String title = String.valueOf(group.get("title"));
            Map<String, Object> candidate = new LinkedHashMap<>();
            String sourceKey = norm;
            List<Asset> matches = byName.getOrDefault("ENTITY|" + norm, List.of());
            String ruleTarget = rules.get("ENTITY|" + norm);
            Asset matched = null;
            String action;
            String state = "ACCEPTED";
            if (ruleTarget != null && assetById.containsKey(ruleTarget)) {
                matched = assetById.get(ruleTarget);
                action = "REUSE";
            } else if (matches.size() == 1) {
                matched = matches.get(0);
                action = "REUSE";
            } else if (matches.isEmpty()) {
                action = "CREATE";
                state = "NEEDS_DECISION";
            } else {
                action = "REVIEW";
                state = "NEEDS_DECISION";
            }
            String targetId;
            int targetVersion = 0;
            Map<String, Object> proposed = new LinkedHashMap<>();
            Map<String, Object> before = null;
            if (matched != null) {
                targetId = matched.id();
                targetVersion = matched.version();
                before = Map.of("id", matched.id(), "code", matched.code(), "name", matched.name(), "version", matched.version(), "attributes", matched.attributes());
                proposed.put("entityId", matched.id());
                proposed.put("code", matched.code());
                proposed.put("name", matched.name());
                proposed.put("entityTitle", title);
                proposed.put("action", "REUSE");
            } else {
                targetId = UUID.randomUUID().toString();
                String code = freeCode("ER_E_" + shortHash(norm, 8).toUpperCase(Locale.ROOT), "BUSINESS", usedCodes);
                usedCodes.add("BUSINESS|" + code);
                proposed.put("entityId", targetId);
                proposed.put("code", code);
                proposed.put("name", title);
                proposed.put("entityTitle", title);
                proposed.put("action", "CREATE");
                proposed.put("attributes", Map.of("description", "来源：Drawio ER图", "source", "ER_IMPORT", "coreEntity", Boolean.TRUE.equals(group.get("core"))));
            }
            entityTargetId.put(norm, targetId);
            entityAction.put(norm, action);
            candidate.put("id", id());
            candidate.put("kind", "ENTITY");
            candidate.put("stable_key", sourceKey);
            candidate.put("name", title);
            candidate.put("target_id", targetId);
            candidate.put("target_version", targetVersion);
            candidate.put("action", action);
            candidate.put("state", state);
            List<Map<String, Object>> fields = new ArrayList<>();
            for (Map<String, Object> field : ((Map<String, Map<String, Object>>) group.get("fields")).values()) {
                Map<String, Object> clean = new LinkedHashMap<>(field);
                clean.remove("occurrences");
                fields.add(clean);
            }
            proposed.put("fields", fields);
            proposed.put("core", Boolean.TRUE.equals(group.get("core")));
            proposed.put("occurrenceCount", ((List<?>) group.get("occurrences")).size());
            candidate.put("proposed", proposed);
            candidate.put("before", before);
            candidate.put("source", Map.of("kind", "ENTITY", "title", title, "occurrences", ((List<Map<String, Object>>) group.get("occurrences")).stream()
                    .map(occ -> Map.of("diagramKey", occ.get("diagramKey"), "pageNo", occ.get("pageNo"), "cardKey", occ.get("cardKey"))).toList()));
            candidate.put("content_hash", contentHash(proposed));
            candidates.add(candidate);

            if ("REVIEW".equals(action)) {
                issues.add(issue("ER07", "REVIEW", "同名实体存在多个候选，需人工确认绑定目标：" + title, candidate, null, null, null,
                        Map.of("candidates", matches.stream().map(Asset::id).toList(), "recommendedAction", "BIND")));
            } else if ("CREATE".equals(action)) {
                issues.add(issue("ER07", "REVIEW", "未匹配到正式实体，需确认新建：" + title, candidate, null, null, null,
                        Map.of("recommendedAction", "CREATE", "proposedCode", proposed.get("code"))));
            }
            if (((Set<?>) group.get("fieldSignatures")).size() > 1) {
                issues.add(issue("ER05", "REVIEW", "同名实体在不同图纸中的字段集合不一致：" + title, candidate, null, null, null,
                        Map.of("fieldSignatures", ((Set<?>) group.get("fieldSignatures")).size(), "recommendedAction", "ACCEPT")));
            }
            if (((Set<?>) group.get("pkSignatures")).size() > 1) {
                issues.add(issue("ER06", "REVIEW", "同名实体存在不同主键定义：" + title, candidate, null, null, null,
                        Map.of("pkSignatures", ((Set<?>) group.get("pkSignatures")).size(), "recommendedAction", "ACCEPT")));
            }
            boolean hasPk = fields.stream().anyMatch(field -> Boolean.TRUE.equals(field.get("pk")));
            if (!hasPk) {
                issues.add(issue("ER01", "REVIEW", "实体缺少 PK 主键标记：" + title, candidate, null, null, null,
                        Map.of("recommendedAction", "ACCEPT", "note", "保留逻辑实体说明，不自动虚构主键")));
            }
        }

        // Attribute candidates.
        for (var entry : groups.entrySet()) {
            String norm = entry.getKey();
            Map<String, Object> group = entry.getValue();
            String title = String.valueOf(group.get("title"));
            String entityId = entityTargetId.get(norm);
            for (Map<String, Object> field : ((Map<String, Map<String, Object>>) group.get("fields")).values()) {
                String name = String.valueOf(field.get("name"));
                String attrNorm = ErParser.norm(name);
                Map<String, Object> proposed = new LinkedHashMap<>();
                proposed.put("entityId", entityId);
                proposed.put("entityName", title);
                proposed.put("name", name);
                proposed.put("pk", field.get("pk"));
                proposed.put("fk", field.get("fk"));
                proposed.put("ordinal", field.get("ordinal"));
                proposed.put("type", null);
                proposed.put("definition", null);
                proposed.put("valueScope", null);
                proposed.put("standard", null);
                proposed.put("sensitiveLevel", null);
                proposed.put("sourceOccurrences", field.get("occurrences"));
                String stable = entityId + "|ATTR|" + attrNorm;
                addErCandidate(candidates, existingEr, batch.id(), "ATTRIBUTE", stable, name, entityId, proposed, Map.of("kind", "ATTRIBUTE", "name", name, "occurrences", field.get("occurrences")));
            }
        }

        // Key candidates: PK and FK per entity.
        for (var entry : groups.entrySet()) {
            String norm = entry.getKey();
            Map<String, Object> group = entry.getValue();
            String title = String.valueOf(group.get("title"));
            String entityId = entityTargetId.get(norm);
            List<String> pks = ((Map<String, Map<String, Object>>) group.get("fields")).values().stream()
                    .filter(field -> Boolean.TRUE.equals(field.get("pk"))).map(field -> String.valueOf(field.get("name"))).toList();
            if (!pks.isEmpty()) {
                Map<String, Object> proposed = new LinkedHashMap<>();
                proposed.put("entityId", entityId);
                proposed.put("entityName", title);
                proposed.put("keyKind", "PK");
                proposed.put("name", title + "主键");
                proposed.put("attributes", pks);
                proposed.put("targetEntityId", null);
                proposed.put("targetAttributes", List.of());
                proposed.put("confirmationState", "CONFIRMED");
                proposed.put("sourceDiagram", firstDiagramKey(group));
                String stable = entityId + "|KEY|PK|" + String.join(",", pks.stream().map(ErParser::norm).toList());
                addErCandidate(candidates, existingEr, batch.id(), "KEY", stable, title + "主键", entityId, proposed,
                        Map.of("kind", "KEY", "keyKind", "PK", "attributes", pks, "diagramKey", firstDiagramKey(group)));
            }
            List<String> unresolvedFk = new ArrayList<>();
            for (Map<String, Object> field : ((Map<String, Map<String, Object>>) group.get("fields")).values()) {
                if (!Boolean.TRUE.equals(field.get("fk"))) continue;
                String name = String.valueOf(field.get("name"));
                List<String> targets = pkIndex.getOrDefault(ErParser.norm(name), List.of()).stream().filter(key -> !key.equals(norm)).distinct().toList();
                String targetNorm = targets.size() == 1 ? targets.get(0) : null;
                String targetId = targetNorm == null ? null : entityTargetId.get(targetNorm);
                String targetAttr = targetNorm == null ? null : name;
                if (targetId == null) unresolvedFk.add(name);
                Map<String, Object> proposed = new LinkedHashMap<>();
                proposed.put("entityId", entityId);
                proposed.put("entityName", title);
                proposed.put("keyKind", "FK");
                proposed.put("name", title + "." + name + " 外键");
                proposed.put("attributes", List.of(name));
                proposed.put("targetEntityId", targetId);
                proposed.put("targetAttributes", targetId == null ? List.of() : List.of(targetAttr));
                proposed.put("confirmationState", targetId == null ? "UNCONFIRMED" : "SUGGESTED");
                proposed.put("sourceDiagram", firstDiagramKey(group));
                String stable = entityId + "|KEY|FK|" + ErParser.norm(name);
                addErCandidate(candidates, existingEr, batch.id(), "KEY", stable, title + "." + name, entityId, proposed,
                        Map.of("kind", "KEY", "keyKind", "FK", "attributes", List.of(name), "diagramKey", firstDiagramKey(group)));
            }
            if (!unresolvedFk.isEmpty()) {
                Map<String, Object> candidate = findCandidate(candidates, "ENTITY", norm);
                issues.add(issue("ER03", "REVIEW", "外键字段未找到唯一目标实体：" + title + "（" + String.join("、", unresolvedFk) + "）",
                        candidate, firstDiagramKey(group), null, null, Map.of("fields", unresolvedFk, "recommendedAction", "ACCEPT", "result", "保留待确认外键，不生成有效物理约束")));
            }
        }

        // Relation candidates from graph edges.
        Map<String, Map<String, Object>> relationCandidatesByKey = new LinkedHashMap<>();
        Map<String, Map<String, Object>> existingErRelationsByKey = new LinkedHashMap<>();
        for (var entry : existingEr.entrySet()) {
            Map<String, Object> row = entry.getValue();
            if ("RELATION".equals(row.get("kind"))) existingErRelationsByKey.put(String.valueOf(row.get("stable_key")), row);
        }
        for (Map<String, Object> doc : diagrams) {
            String diagramKey = topicKey(doc);
            for (Object rawPage : (List<?>) doc.get("pages")) {
                Map<String, Object> page = castMap(rawPage);
                Set<String> seenSignatures = new HashSet<>();
                Map<String, String> keyToTitle = new HashMap<>();
                for (Object rawCard : (List<?>) page.get("cards")) {
                    Map<String, Object> card = castMap(rawCard);
                    keyToTitle.put(String.valueOf(card.get("key")), String.valueOf(card.get("title")));
                }
                for (Object rawEdge : (List<?>) page.get("edges")) {
                    Map<String, Object> edge = castMap(rawEdge);
                    if (!Boolean.TRUE.equals(edge.get("entityEdge"))) continue;
                    String sourceKey = String.valueOf(edge.get("sourceKey"));
                    String targetKey = String.valueOf(edge.get("targetKey"));
                    String sourceTitle = keyToTitle.get(sourceKey), targetTitle = keyToTitle.get(targetKey);
                    String sourceNorm = ErParser.norm(sourceTitle), targetNorm = ErParser.norm(targetTitle);
                    String sourceId = entityTargetId.get(sourceNorm), targetId = entityTargetId.get(targetNorm);
                    String rawLabel = String.valueOf(edge.get("label"));
                    String cardinality = cardinality(rawLabel);
                    String signature = sourceKey + "|" + targetKey + "|" + ErParser.norm(rawLabel);
                    boolean duplicate = !seenSignatures.add(signature);
                    if (duplicate) {
                        issues.add(issue("ER10", "REVIEW", "图纸中存在重复连线：" + sourceTitle + " → " + targetTitle + "（" + rawLabel + "）",
                                null, diagramKey, number(page.get("pageNo")), number(edge.get("occurrence")),
                                Map.of("recommendedAction", "ACCEPT", "result", "去重保留一条关系，保留全部图形来源")));
                    }
                    if (sourceId == null || targetId == null) {
                        issues.add(issue("ER08", "ERROR", "实体连线端点无法解析：" + sourceTitle + " → " + targetTitle,
                                null, diagramKey, number(page.get("pageNo")), number(edge.get("occurrence")), Map.of("recommendedAction", "SKIP")));
                        continue;
                    }
                    boolean reverse = "N:1".equals(cardinality);
                    String normSource = reverse ? targetId : sourceId;
                    String normTarget = reverse ? sourceId : targetId;
                    String normCard = reverse ? "1:N" : cardinality;
                    String relationKey = normSource + "|REL|" + normTarget + "|" + normCard;
                    Map<String, Object> existing = null;
                    {
                        for (var rel : existingRelations.values()) {
                            boolean same = (rel.get("sourceId").equals(normSource) && rel.get("targetId").equals(normTarget))
                                    || (rel.get("sourceId").equals(normTarget) && rel.get("targetId").equals(normSource));
                            if (same && rel.get("sourceRelationId") != null) {
                                existing = rel;
                                break;
                            }
                        }
                    }
                    final Map<String, Object> existingRel = existing;
                    final String sTitle = sourceTitle, tTitle = targetTitle;
                    final String normSourceFinal = normSource, normTargetFinal = normTarget, normCardFinal = normCard;
                    Map<String, Object> relProposed = relationCandidatesByKey.computeIfAbsent(relationKey, key -> {
                        Map<String, Object> proposed = new LinkedHashMap<>();
                        proposed.put("sourceId", normSourceFinal);
                        proposed.put("targetId", normTargetFinal);
                        proposed.put("sourceName", reverse ? tTitle : sTitle);
                        proposed.put("targetName", reverse ? sTitle : tTitle);
                        proposed.put("originalSourceId", sourceId);
                        proposed.put("originalTargetId", targetId);
                        proposed.put("originalSourceName", sTitle);
                        proposed.put("originalTargetName", tTitle);
                        proposed.put("cardinality", "UNKNOWN".equals(normCardFinal) ? "UNKNOWN" : normCardFinal);
                        proposed.put("rawCardinality", rawLabel);
                        proposed.put("relationKey", key);
                        proposed.put("relationType", existingRel == null ? "RELATES_TO" : String.valueOf(existingRel.getOrDefault("relationType", "RELATES_TO")));
                        proposed.put("sourceRelationId", existingRel == null ? null : existingRel.get("sourceRelationId"));
                        proposed.put("relationName", existingRel == null ? (sTitle + "—" + tTitle) : existingRel.get("relationName"));
                        proposed.put("description", existingRel == null ? "" : existingRel.get("description"));
                        proposed.put("constraintText", existingRel == null ? "" : existingRel.get("constraintText"));
                        proposed.put("ruleText", existingRel == null ? "" : existingRel.get("ruleText"));
                        proposed.put("attributes", List.of());
                        proposed.put("sourceOccurrences", new ArrayList<Map<String, Object>>());
                        proposed.put("confirmationState", "UNKNOWN".equals(normCardFinal) ? "UNCONFIRMED" : "SUGGESTED");
                        return proposed;
                    });
                    ((List<Map<String, Object>>) relProposed.get("sourceOccurrences")).add(Map.of("diagramKey", diagramKey,
                            "pageNo", page.get("pageNo"), "occurrence", edge.get("occurrence"), "cellId", edge.get("id"),
                            "rawLabel", rawLabel, "originalSource", sourceId, "originalTarget", targetId));
                    if ("UNKNOWN".equals(normCard)) {
                        issues.add(issue("ER09", "REVIEW", "实体关系缺少明确基数：" + sourceTitle + " → " + targetTitle,
                                null, diagramKey, number(page.get("pageNo")), number(edge.get("occurrence")),
                                Map.of("recommendedAction", "ACCEPT", "relationKey", relationKey, "result", "保留 UNKNOWN，不默认为 1:N")));
                    }
                }
            }
        }
        for (var entry : relationCandidatesByKey.entrySet()) {
            String relationKey = entry.getKey();
            Map<String, Object> proposed = entry.getValue();
            Map<String, Object> candidate = addErCandidate(candidates, existingEr, batch.id(), "RELATION", relationKey,
                    String.valueOf(proposed.get("relationName")), String.valueOf(proposed.get("sourceId")), proposed,
                    Map.of("kind", "RELATION", "occurrences", proposed.get("sourceOccurrences")));
            if ("UNKNOWN".equals(proposed.get("cardinality")) && candidate != null) {
                for (Map<String, Object> issue : issues) {
                    if ("ER09".equals(issue.get("rule_code")) && relationKey.equals(castMap(issue.get("detail")).get("relationKey")) && issue.get("candidate_id") == null) {
                        issue.put("candidate_id", candidate.get("id"));
                        issue.put("candidate", candidate);
                    }
                }
            }
        }

        // Diagram candidates.
        for (Map<String, Object> doc : diagrams) {
            String topic = String.valueOf(doc.get("topic"));
            String topicKey = topicKey(doc);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("title", doc.get("diagramName"));
            payload.put("topic", topic);
            payload.put("sourceFileName", doc.get("sourceFileName"));
            payload.put("sourceSha256", doc.get("sourceSha256"));
            payload.put("relativePath", doc.get("relativePath"));
            List<Map<String, Object>> pages = new ArrayList<>();
            for (Object rawPage : (List<?>) doc.get("pages")) {
                Map<String, Object> page = castMap(rawPage);
                Map<String, Object> clean = new LinkedHashMap<>(page);
                // Replace raw cards with cards carrying stable formal bindings and merged field metadata.
                List<Map<String, Object>> cards = new ArrayList<>();
                for (Object rawCard : (List<?>) page.get("cards")) {
                    Map<String, Object> card = castMap(rawCard);
                    Map<String, Object> copy = new LinkedHashMap<>(card);
                    String norm = ErParser.norm(String.valueOf(card.get("title")));
                    copy.put("entityId", entityTargetId.get(norm));
                    Map<String, Object> group = groups.get(norm);
                    if (group != null) {
                        List<Map<String, Object>> merged = new ArrayList<>();
                        for (Map<String, Object> field : ((Map<String, Map<String, Object>>) group.get("fields")).values()) {
                            Map<String, Object> f = new LinkedHashMap<>(field);
                            f.remove("occurrences");
                            merged.add(f);
                        }
                        copy.put("fields", merged);
                    }
                    cards.add(copy);
                }
                clean.put("cards", cards);
                for (Object rawEdge : (List<?>) page.get("edges")) {
                    Map<String, Object> edge = castMap(rawEdge);
                    if (Boolean.TRUE.equals(edge.get("entityEdge"))) edge.put("cardinality", cardinality(String.valueOf(edge.get("label"))));
                }
                pages.add(clean);
            }
            payload.put("pages", pages);
            List<Map<String, Object>> objectRefs = new ArrayList<>();
            for (Object rawPage : (List<?>) doc.get("pages")) {
                Map<String, Object> page = castMap(rawPage);
                for (Object name : (List<?>) page.get("objects")) {
                    String objectName = String.valueOf(name);
                    List<Asset> matches = byName.getOrDefault("BUSINESS_OBJECT|" + ErParser.norm(objectName), List.of());
                    objectRefs.add(Map.of("name", objectName, "targetId", matches.size() == 1 ? matches.get(0).id() : "", "matched", matches.size() == 1));
                }
            }
            payload.put("objectRefs", objectRefs);
            payload.put("notes", doc.get("notes") == null ? List.of() : doc.get("notes"));
            String stable = "topic:" + ErParser.norm(topic);
            Map<String, Object> candidate = addErCandidate(candidates, existingEr, batch.id(), "DIAGRAM", stable,
                    String.valueOf(doc.get("diagramName")), null, payload, Map.of("kind", "DIAGRAM", "topic", topic, "diagramKey", topicKey));
            candidate.put("name", String.valueOf(doc.get("diagramName")));
            candidate.put("proposed", payload);
            candidate.put("content_hash", contentHash(payload));
            candidate.put("target_id", existingEr.containsKey("DIAGRAM|" + stable) ? existingEr.get("DIAGRAM|" + stable).get("object_id") : null);
            if (existingEr.containsKey("DIAGRAM|" + stable)) {
                Map<String, Object> old = existingEr.get("DIAGRAM|" + stable);
                candidate.put("target_version", old.get("version_no"));
                candidate.put("action", String.valueOf(old.get("payload_hash")).equals(candidate.get("content_hash")) ? "UNCHANGED" : "UPDATE");
            } else {
                candidate.put("action", "CREATE");
            }
            candidate.put("state", "ACCEPTED");
        }

        // Notes and duplicate IDs as review items.
        for (Map<String, Object> doc : diagrams) {
            String diagramKey = topicKey(doc);
            for (Object rawPage : (List<?>) doc.get("pages")) {
                Map<String, Object> page = castMap(rawPage);
                for (Object rawId : (List<?>) page.get("duplicateIds")) {
                    issues.add(issue("ER14", "REVIEW", "图元原始编号重复，已按出现序号区分：" + rawId, null, diagramKey,
                            number(page.get("pageNo")), null, Map.of("recommendedAction", "ACCEPT", "occurrencePreserved", true)));
                }
                for (Object rawNote : (List<?>) page.get("notes")) {
                    Map<String, Object> note = castMap(rawNote);
                    issues.add(issue("ER13", "REVIEW", "图纸包含待确认事项：" + truncate(String.valueOf(note.get("text")).replace('\n', ' '), 180),
                            null, diagramKey, number(page.get("pageNo")), null, Map.of("recommendedAction", "ACCEPT", "note", note.get("text"), "nodeId", note.get("nodeId"))));
                }
            }
        }
        for (String parseIssue : parseIssues) {
            String[] parts = parseIssue.split("\\|", 3);
            issues.add(issue("ER15", "ERROR", "文件解析失败：" + parts[1] + "（" + parts[2] + "）", null, null, null, null,
                    Map.of("fileName", parts[1], "error", parts[2], "recommendedAction", "FIX_SOURCE")));
        }

        // Persist candidates and issues in one transaction-like chunk.
        persistCandidatesAndIssues(batch, candidates, issues, diagrams, fileCount, pageCount, cardCount, fieldCount, edgeCount);
    }

    private void persistCandidatesAndIssues(Batch batch, List<Map<String, Object>> candidates, List<Map<String, Object>> issues,
                                            List<Map<String, Object>> diagrams, int fileCount, int pageCount, int cardCount,
                                            int fieldCount, int edgeCount) {
        String org = batch.orgId();
        // Remove any stale generated rows for a retry of the same batch.
        jdbc.update("DELETE FROM eam_er_issue WHERE org_id = ? AND batch_id = ?", org, batch.id());
        jdbc.update("DELETE FROM eam_er_candidate WHERE org_id = ? AND batch_id = ?", org, batch.id());
        for (Map<String, Object> c : candidates) {
            jdbc.update("""
                    INSERT INTO eam_er_candidate (id, org_id, batch_id, kind, stable_key, name, target_id, target_version,
                        action, state, revision, source_json, proposed_json, before_json, content_hash, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?, ?, ?, ?)
                    """, c.get("id"), org, batch.id(), c.get("kind"), truncate(String.valueOf(c.get("stable_key")), 480),
                    truncate(String.valueOf(c.get("name")), 390), c.get("target_id"), c.get("target_version") == null ? null : ((Number) c.get("target_version")).intValue(),
                    c.get("action"), c.get("state"), c.get("source") == null ? null : data.encode(c.get("source")),
                    data.encode(c.get("proposed")), c.get("before") == null ? null : data.encode(c.get("before")),
                    c.get("content_hash"), now(), now());
        }
        String currentPackageHash = packageHash(diagrams);
        Map<String, String> priorResolutions = new LinkedHashMap<>();
        jdbc.query("""
                SELECT i.rule_code, i.diagram_key, i.page_no, i.occurrence_no, i.message, c.stable_key, p.id AS prior_batch
                FROM eam_er_issue i JOIN eam_er_import p ON p.id = i.batch_id
                LEFT JOIN eam_er_candidate c ON c.id = i.candidate_id
                WHERE i.org_id = ? AND p.source_set = ? AND p.package_hash = ? AND p.id <> ? AND i.state = 'RESOLVED'
                ORDER BY i.created_at
                """, (RowCallbackHandler) rs -> {
            String key = issueReuseKey(rs.getString("rule_code"), rs.getString("diagram_key"), rs.getString("message"));
            priorResolutions.putIfAbsent(key, rs.getString("prior_batch"));
        }, org, batch.sourceSet(), currentPackageHash, batch.id());
        int resolvedByReuse = 0;
        for (Map<String, Object> issue : issues) {
            Map<String, Object> c = castMap(issue.get("candidate"));
            String rule = String.valueOf(issue.get("rule_code"));
            String key = issueReuseKey(rule, issue.get("diagram_key") == null ? null : String.valueOf(issue.get("diagram_key")), String.valueOf(issue.get("message")));
            String priorBatch = !List.of("ER07", "ER08", "ER15", "ER20").contains(rule) ? priorResolutions.get(key) : null;
            String issueState = priorBatch == null ? "OPEN" : "RESOLVED";
            if (priorBatch != null) {
                resolvedByReuse++;
                jdbc.update("""
                        INSERT INTO eam_er_issue (id, org_id, batch_id, rule_code, severity, state, message, candidate_id,
                            diagram_key, page_no, occurrence_no, detail_json, resolution_json, resolved_at, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, issue.get("id"), org, batch.id(), rule, issue.get("severity"), issueState,
                        truncate(String.valueOf(issue.get("message")), 1900), c == null ? null : c.get("id"), issue.get("diagram_key"),
                        issue.get("page_no"), issue.get("occurrence_no"), data.encode(issue.get("detail")),
                        data.encode(Map.of("autoReused", true, "priorBatchId", priorBatch, "reason", "沿用相同资料已确认的裁决")), now(), now());
            } else {
                jdbc.update("""
                        INSERT INTO eam_er_issue (id, org_id, batch_id, rule_code, severity, state, message, candidate_id,
                            diagram_key, page_no, occurrence_no, detail_json, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, issue.get("id"), org, batch.id(), rule, issue.get("severity"), issueState,
                        truncate(String.valueOf(issue.get("message")), 1900), c == null ? null : c.get("id"), issue.get("diagram_key"),
                        issue.get("page_no"), issue.get("occurrence_no"), data.encode(issue.get("detail")), now());
            }
        }
        int totalIssues = issues.size();
        int errorCount = (int) issues.stream().filter(i -> "ERROR".equals(i.get("severity")) && !resolvedByReuse(priorResolutions, i)).count();
        int open = totalIssues - resolvedByReuse;
        String state = open == 0 ? "READY" : "NEEDS_DECISION";
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("files", fileCount);
        stats.put("pages", pageCount);
        stats.put("cards", cardCount);
        stats.put("fields", fieldCount);
        stats.put("edges", edgeCount);
        stats.put("diagrams", diagrams.size());
        stats.put("candidates", candidates.size());
        stats.put("issues", totalIssues);
        stats.put("errors", errorCount);
        stats.put("issueByRule", issueByRule(issues));
        jdbc.update("""
                UPDATE eam_er_import SET state = ?, phase = 'MATCH', file_count = ?, page_count = ?, card_count = ?,
                    field_count = ?, edge_count = ?, issue_count = ?, error_count = ?, stats_json = ?,
                    package_hash = ?, revision = revision + 1, updated_at = ? WHERE id = ?
                """, state, fileCount, pageCount, cardCount, fieldCount, edgeCount, totalIssues, errorCount, data.encode(stats),
                currentPackageHash, now(), batch.id());
    }

    private static String packageHash(List<Map<String, Object>> diagrams) {
        StringBuilder builder = new StringBuilder();
        for (Map<String, Object> doc : diagrams) builder.append(doc.get("sourceSha256")).append('|');
        return sha256(builder.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String issueReuseKey(String rule, String diagramKey, String message) {
        return rule + "|" + (diagramKey == null ? "" : diagramKey) + "|" + message;
    }

    private static boolean resolvedByReuse(Map<String, String> prior, Map<String, Object> issue) {
        String rule = String.valueOf(issue.get("rule_code"));
        if (List.of("ER07", "ER08", "ER15", "ER20").contains(rule)) return false;
        return prior.containsKey(issueReuseKey(rule, issue.get("diagram_key") == null ? null : String.valueOf(issue.get("diagram_key")), String.valueOf(issue.get("message"))));
    }

    private static Map<String, Object> issueByRule(List<Map<String, Object>> issues) {
        Map<String, Object> counts = new LinkedHashMap<>();
        for (Map<String, Object> issue : issues) counts.merge(String.valueOf(issue.get("rule_code")), 1, (a, b) -> ((Number) a).intValue() + ((Number) b).intValue());
        return counts;
    }

    private static Map<String, Object> issue(String rule, String severity, String message, Map<String, Object> candidate,
                                             String diagramKey, Integer pageNo, Integer occurrence, Map<String, Object> detail) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", id());
        map.put("rule_code", rule);
        map.put("severity", severity);
        map.put("message", message);
        map.put("candidate", candidate);
        map.put("candidate_id", candidate == null ? null : candidate.get("id"));
        map.put("diagram_key", diagramKey);
        map.put("page_no", pageNo);
        map.put("occurrence_no", occurrence);
        map.put("detail", detail);
        return map;
    }

    private Map<String, Object> addErCandidate(List<Map<String, Object>> candidates, Map<String, Map<String, Object>> existingEr,
                                               String batchId, String kind, String stableKey, String name, String ownerId,
                                               Map<String, Object> proposed, Map<String, Object> source) {
        String hash = contentHash(proposed);
        Map<String, Object> old = existingEr.get(kind + "|" + stableKey);
        String action;
        String state = "ACCEPTED";
        String objectId = null;
        Integer version = null;
        if (old != null) {
            objectId = String.valueOf(old.get("object_id"));
            version = ((Number) old.get("version_no")).intValue();
            action = Objects.equals(old.get("payload_hash"), hash) ? "UNCHANGED" : "UPDATE";
        } else {
            action = "CREATE";
        }
        Map<String, Object> candidate = new LinkedHashMap<>();
        candidate.put("id", id());
        candidate.put("kind", kind);
        candidate.put("stable_key", stableKey);
        candidate.put("name", name);
        candidate.put("target_id", objectId);
        candidate.put("target_version", version);
        candidate.put("action", action);
        candidate.put("state", state);
        candidate.put("proposed", proposed);
        candidate.put("source", source);
        candidate.put("content_hash", hash);
        candidates.add(candidate);
        return candidate;
    }

    private static Map<String, Object> findCandidate(List<Map<String, Object>> candidates, String kind, String stable) {
        for (Map<String, Object> candidate : candidates) if (kind.equals(candidate.get("kind")) && stable.equals(candidate.get("stable_key"))) return candidate;
        return null;
    }

    private Map<String, Map<String, Object>> loadExistingEr(String org, String baseline) {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        if (baseline == null) return result;
        jdbc.query("""
                SELECT o.id AS object_id, o.kind, o.stable_key, o.owner_id, o.target_id, m.version_no, v.payload_hash, v.payload_json
                FROM eam_er_baseline_member m
                JOIN eam_er_object o ON o.org_id = m.org_id AND o.id = m.object_id
                JOIN eam_er_version v ON v.org_id = m.org_id AND v.object_id = m.object_id AND v.version_no = m.version_no
                WHERE m.org_id = ? AND m.baseline_id = ?
                """, (RowCallbackHandler) rs -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("object_id", rs.getString("object_id"));
            row.put("kind", rs.getString("kind"));
            row.put("stable_key", rs.getString("stable_key"));
            row.put("owner_id", rs.getString("owner_id"));
            row.put("target_id", rs.getString("target_id"));
            row.put("version_no", rs.getInt("version_no"));
            Map<String, Object> storedPayload = data.decode(rs.getString("payload_json"), Map.class);
            row.put("payload_hash", contentHash(storedPayload));
            row.put("payload", storedPayload);
            result.put(rs.getString("kind") + "|" + rs.getString("stable_key"), row);
        }, org, baseline);
        return result;
    }

    private Map<String, Map<String, Object>> loadExistingRelations(String org, String baseline) {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        if (baseline == null) return result;
        jdbc.query("""
                SELECT r.source_id, r.target_id, r.relation_type, r.source_relation_id, r.relation_name, r.metadata_json
                FROM eam_baseline_member m
                JOIN eam_relation_version r ON r.org_id = m.org_id AND r.source_id = m.asset_id AND r.source_version = m.version_number
                JOIN eam_baseline_member t ON t.org_id = r.org_id AND t.baseline_id = m.baseline_id AND t.asset_id = r.target_id
                WHERE m.org_id = ? AND m.baseline_id = ?
                """, (RowCallbackHandler) rs -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("sourceId", rs.getString("source_id"));
            row.put("targetId", rs.getString("target_id"));
            row.put("relationType", rs.getString("relation_type"));
            row.put("sourceRelationId", rs.getString("source_relation_id"));
            row.put("relationName", rs.getString("relation_name"));
            Map<String, Object> metadata = parseMap(rs.getString("metadata_json"));
            row.put("description", metadata.getOrDefault("description", ""));
            row.put("constraintText", metadata.getOrDefault("constraint", metadata.getOrDefault("constraintText", "")));
            row.put("ruleText", metadata.getOrDefault("rule", metadata.getOrDefault("ruleText", "")));
            String key = rs.getString("source_id") + "|" + rs.getString("target_id") + "|" + rs.getString("relation_type");
            result.put(key, row);
        }, org, baseline);
        return result;
    }

    private static Map<String, Object> parseMap(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, Map.class);
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private static String topicKey(Map<String, Object> doc) {
        return String.valueOf(doc.get("topic"));
    }

    private static String firstDiagramKey(Map<String, Object> group) {
        Object raw = group.get("occurrences");
        if (raw instanceof List<?> list && !list.isEmpty()) return String.valueOf(castMap(list.get(0)).get("diagramKey"));
        return "";
    }

    private static String extractTopic(List<Map<String, Object>> diagrams, String fileId) {
        for (Map<String, Object> doc : diagrams) if (String.valueOf(doc.get("fileId")).equals(fileId)) return String.valueOf(doc.get("topic"));
        return null;
    }

    private static String freeCode(String candidate, String domain, Set<String> used) {
        String code = candidate.replaceAll("[^A-Z0-9._-]", "_").toUpperCase(Locale.ROOT);
        if (code.length() > 60) code = code.substring(0, 60);
        String base = code;
        int suffix = 1;
        while (used.contains(domain + "|" + code)) code = (base.length() > 56 ? base.substring(0, 56) : base) + "_" + suffix++;
        return code;
    }

    private static String cardinality(String label) {
        if (label == null || label.isBlank()) return "UNKNOWN";
        Matcher matcher = CARDINALITY.matcher(label);
        if (!matcher.find()) return "UNKNOWN";
        String value = matcher.group(1).replaceAll("\\s+", "").replace('：', ':').toUpperCase(Locale.ROOT);
        if (value.equals("1:N") || value.equals("N:1") || value.equals("1:1") || value.equals("N:M")) return value;
        return "UNKNOWN";
    }

    // ------------------------------------------------------------------ read APIs & decisions

    Object collection(CurrentUser actor, String batchId, String collection, Map<String, String> params) {
        Batch batch = batch(actor.orgId(), batchId);
        String org = batch.orgId();
        return switch (collection == null ? "" : collection) {
            case "files" -> jdbc.query("""
                    SELECT id, relative_path, file_name, sha256, size_bytes, storage_key, topic, state, error_message, created_at
                    FROM eam_er_file WHERE org_id = ? AND batch_id = ? ORDER BY relative_path, id
                    """, (rs, row) -> mapOfNonNull("id", rs.getString("id"), "relativePath", rs.getString("relative_path"),
                    "fileName", rs.getString("file_name"), "sha256", rs.getString("sha256"), "sizeBytes", rs.getLong("size_bytes"),
                    "topic", rs.getString("topic"), "state", rs.getString("state"), "errorMessage", rs.getString("error_message"),
                    "createdAt", rs.getObject("created_at", OffsetDateTime.class)), org, batch.id());
            case "issues" -> jdbc.query("""
                    SELECT i.*, c.kind AS candidate_kind, c.name AS candidate_name, c.target_id AS candidate_target, c.action AS candidate_action
                    FROM eam_er_issue i LEFT JOIN eam_er_candidate c ON c.id = i.candidate_id
                    WHERE i.org_id = ? AND i.batch_id = ? ORDER BY CASE i.severity WHEN 'ERROR' THEN 0 WHEN 'REVIEW' THEN 1 ELSE 2 END, i.rule_code, i.created_at
                    """, (rs, row) -> {
                Map<String, Object> issue = new LinkedHashMap<>();
                issue.put("id", rs.getString("id"));
                issue.put("ruleCode", rs.getString("rule_code"));
                issue.put("severity", rs.getString("severity"));
                issue.put("state", rs.getString("state"));
                issue.put("message", rs.getString("message"));
                issue.put("candidateId", rs.getString("candidate_id"));
                issue.put("candidateKind", rs.getString("candidate_kind"));
                issue.put("candidateName", rs.getString("candidate_name"));
                issue.put("candidateTarget", rs.getString("candidate_target"));
                issue.put("candidateAction", rs.getString("candidate_action"));
                issue.put("diagramKey", rs.getString("diagram_key"));
                issue.put("pageNo", rs.getObject("page_no"));
                issue.put("occurrenceNo", rs.getObject("occurrence_no"));
                issue.put("detail", data.node(rs.getString("detail_json")));
                issue.put("resolution", data.node(rs.getString("resolution_json")));
                issue.put("resolvedBy", rs.getString("resolved_by"));
                issue.put("resolvedAt", rs.getObject("resolved_at", OffsetDateTime.class));
                return issue;
            }, org, batch.id());
            case "candidates" -> candidateCollection(batch, params);
            case "reviews" -> jdbc.query("""
                    SELECT * FROM eam_er_review WHERE org_id = ? AND batch_id = ? ORDER BY created_at DESC, id
                    """, (rs, row) -> mapOfNonNull("id", rs.getString("id"), "roundNumber", rs.getInt("round_number"),
                    "reviewerId", rs.getString("reviewer_id"), "decision", rs.getString("decision"), "digest", rs.getString("digest"),
                    "comment", rs.getString("comment"), "createdAt", rs.getObject("created_at", OffsetDateTime.class)), org, batch.id());
            case "diagrams" -> collectionDiagrams(batch);
            default -> throw error(BAD_REQUEST, "不支持的 ER 批次集合：" + collection);
        };
    }

    private Object candidateCollection(Batch batch, Map<String, String> params) {
        String kind = params == null ? "" : params.getOrDefault("kind", "").strip();
        String keyword = params == null ? "" : params.getOrDefault("keyword", params.getOrDefault("search", "")).strip().toLowerCase(Locale.ROOT);
        StringBuilder where = new StringBuilder(" WHERE org_id = ? AND batch_id = ?");
        var args = new ArrayList<Object>();
        args.add(batch.orgId());
        args.add(batch.id());
        if (!kind.isBlank()) { where.append(" AND kind = ?"); args.add(kind); }
        if (!keyword.isBlank()) {
            where.append(" AND (LOWER(COALESCE(name, '')) LIKE ? OR LOWER(COALESCE(stable_key, '')) LIKE ? OR LOWER(COALESCE(target_id, '')) LIKE ?)");
            String like = "%" + keyword + "%";
            args.add(like); args.add(like); args.add(like);
        }
        boolean paged = params != null && (params.containsKey("page") || params.containsKey("pageSize"));
        if (!paged) {
            return jdbc.query("SELECT * FROM eam_er_candidate" + where + " ORDER BY kind, name, id", (rs, row) -> candidateView(rs), args.toArray());
        }
        int page = Math.max(1, intParam(params, "page", 1));
        int size = Math.max(1, Math.min(200, intParam(params, "pageSize", 50)));
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM eam_er_candidate" + where, Long.class, args.toArray());
        var pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((page - 1) * size);
        var items = jdbc.query("SELECT * FROM eam_er_candidate" + where + " ORDER BY kind, name, id LIMIT ? OFFSET ?", (rs, row) -> candidateView(rs), pageArgs.toArray());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("total", total == null ? 0 : total);
        result.put("page", page);
        result.put("pageSize", size);
        return result;
    }

    private static int intParam(Map<String, String> params, String key, int fallback) {
        try { return Integer.parseInt(String.valueOf(params.get(key)).strip()); }
        catch (Exception ex) { return fallback; }
    }

    private Map<String, Object> candidateView(ResultSet rs) throws SQLException {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", rs.getString("id"));
        map.put("kind", rs.getString("kind"));
        map.put("stableKey", rs.getString("stable_key"));
        map.put("name", rs.getString("name"));
        map.put("targetId", rs.getString("target_id"));
        map.put("targetVersion", rs.getObject("target_version"));
        map.put("action", rs.getString("action"));
        map.put("state", rs.getString("state"));
        map.put("revision", rs.getInt("revision"));
        map.put("contentHash", rs.getString("content_hash"));
        map.put("proposed", data.node(rs.getString("proposed_json")));
        map.put("before", data.node(rs.getString("before_json")));
        map.put("source", data.node(rs.getString("source_json")));
        return map;
    }

    private List<Map<String, Object>> collectionDiagrams(Batch batch) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> c : jdbc.query("SELECT * FROM eam_er_candidate WHERE org_id = ? AND batch_id = ? AND kind = 'DIAGRAM'",
                (rs, row) -> candidateView(rs), batch.orgId(), batch.id())) {
            Map<String, Object> proposed = castMap(c.get("proposed"));
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("candidateId", c.get("id"));
            summary.put("name", c.get("name"));
            summary.put("topic", proposed.get("topic"));
            summary.put("action", c.get("action"));
            summary.put("state", c.get("state"));
            summary.put("stats", proposed.get("stats"));
            summary.put("pages", proposed.get("pages") == null ? 0 : ((List<?>) proposed.get("pages")).size());
            result.add(summary);
        }
        return result;
    }

    private Map<String, Long> groupedCounts(String sql, Object... args) {
        Map<String, Long> result = new LinkedHashMap<>();
        jdbc.query(sql, (RowCallbackHandler) rs -> result.put(rs.getString("label"), rs.getLong("total")), args);
        return result;
    }

    Map<String, Object> reconciliation(CurrentUser actor, String batchId) {
        Batch batch = batch(actor.orgId(), batchId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("batchId", batch.id());
        result.put("state", batch.state());
        result.put("baseBaselineId", batch.baseBaselineId());
        result.put("publishedBaselineId", batch.publishedBaselineId());
        Map<String, Long> byKind = groupedCounts("SELECT kind AS label, COUNT(*) AS total FROM eam_er_candidate WHERE org_id = ? AND batch_id = ? GROUP BY kind", batch.orgId(), batch.id());
        Map<String, Long> byAction = groupedCounts("SELECT action AS label, COUNT(*) AS total FROM eam_er_candidate WHERE org_id = ? AND batch_id = ? GROUP BY action", batch.orgId(), batch.id());
        Map<String, Long> byState = groupedCounts("SELECT state AS label, COUNT(*) AS total FROM eam_er_candidate WHERE org_id = ? AND batch_id = ? GROUP BY state", batch.orgId(), batch.id());
        Map<String, Long> issueByRule = groupedCounts("SELECT rule_code AS label, COUNT(*) AS total FROM eam_er_issue WHERE org_id = ? AND batch_id = ? GROUP BY rule_code", batch.orgId(), batch.id());
        Map<String, Long> openBySeverity = groupedCounts("SELECT severity AS label, COUNT(*) AS total FROM eam_er_issue WHERE org_id = ? AND batch_id = ? AND state = 'OPEN' GROUP BY severity", batch.orgId(), batch.id());
        result.put("candidatesByKind", byKind);
        result.put("candidatesByAction", byAction);
        result.put("candidatesByState", byState);
        result.put("issuesByRule", issueByRule);
        result.put("openIssuesBySeverity", openBySeverity);
        result.put("source", Map.of("files", batch.fileCount(), "pages", batch.pageCount(), "cards", batch.cardCount(),
                "fields", batch.fieldCount(), "edges", batch.edgeCount()));
        result.put("released", Map.of("baselineId", batch.publishedBaselineId() == null ? "" : batch.publishedBaselineId(),
                "round", batch.roundNumber(), "state", batch.state()));
        return result;
    }

    @Transactional
    public Map<String, Object> decide(CurrentUser actor, String batchId, Map<String, Object> body) {
        if (!List.of("ADMIN", "DESIGNER").contains(actor.role())) throw error(FORBIDDEN, "当前账号不能裁决 ER 导入问题");
        Batch batch = batch(actor.orgId(), batchId);
        if (List.of("PUBLISHED", "NO_CHANGE", "IN_REVIEW", "CANCELLED").contains(batch.state())) throw error(CONFLICT, "当前批次状态不允许继续裁决：" + batch.state());
        String org = batch.orgId();
        String reason = body.get("reason") == null ? "人工确认" : String.valueOf(body.get("reason"));
        String action = body.get("action") == null ? "ACCEPT" : String.valueOf(body.get("action")).strip().toUpperCase(Locale.ROOT);
        String candidateId = body.get("candidateId") == null ? null : String.valueOf(body.get("candidateId"));
        String targetId = body.get("targetId") == null || String.valueOf(body.get("targetId")).isBlank() ? null : String.valueOf(body.get("targetId"));
        if (candidateId != null && !candidateId.isBlank()) {
            Map<String, Object> candidate = jdbc.query("SELECT * FROM eam_er_candidate WHERE org_id = ? AND batch_id = ? AND id = ?",
                    (rs, row) -> candidateView(rs), org, batch.id(), candidateId).stream().findFirst()
                    .orElseThrow(() -> error(NOT_FOUND, "候选记录不存在"));
            applyCandidateDecision(actor, batch, candidate, action, targetId, reason, null);
            jdbc.update("UPDATE eam_er_issue SET state = 'RESOLVED', resolution_json = ?, resolved_by = ?, resolved_at = ? WHERE org_id = ? AND batch_id = ? AND candidate_id = ? AND state = 'OPEN'",
                    data.encode(Map.of("action", action, "reason", reason)), actor.id(), now(), org, batch.id(), candidateId);
        } else {
            String ruleCode = body.get("ruleCode") == null ? null : String.valueOf(body.get("ruleCode"));
            List<?> issueIds = body.get("issueIds") instanceof List<?> list ? list : List.of();
            List<Map<String, Object>> issues;
            if (!issueIds.isEmpty()) {
                issues = new ArrayList<>();
                for (Object issueId : issueIds) {
                    issues.addAll(jdbc.query("SELECT * FROM eam_er_issue WHERE org_id = ? AND batch_id = ? AND id = ? AND state = 'OPEN'",
                            (rs, row) -> issueMap(rs), org, batch.id(), String.valueOf(issueId)));
                }
            } else if (ruleCode != null) {
                issues = jdbc.query("SELECT * FROM eam_er_issue WHERE org_id = ? AND batch_id = ? AND rule_code = ? AND state = 'OPEN' ORDER BY created_at",
                        (rs, row) -> issueMap(rs), org, batch.id(), ruleCode);
            } else {
                throw error(BAD_REQUEST, "需要指定 candidateId、issueIds 或 ruleCode");
            }
            for (Map<String, Object> issue : issues) {
                applyIssueDecision(actor, batch, issue, action, targetId, reason);
            }
        }
        revalidate(actor, batch.id());
        return detail(actor, batch.id());
    }

    private void applyIssueDecision(CurrentUser actor, Batch batch, Map<String, Object> issue, String action, String targetId, String reason) {
        String org = batch.orgId();
        String rule = String.valueOf(issue.get("ruleCode"));
        String candidateId = issue.get("candidateId") == null ? null : String.valueOf(issue.get("candidateId"));
        String effective = action;
        String chosenTarget = targetId;
        if ("ER07".equals(rule) && candidateId != null) {
            Map<String, Object> candidate = jdbc.query("SELECT * FROM eam_er_candidate WHERE org_id = ? AND id = ?",
                    (rs, row) -> candidateView(rs), org, candidateId).stream().findFirst().orElse(null);
            if (candidate != null) {
                if ("CREATE".equals(action)) {
                    effective = "CREATE";
                } else if ("BIND".equals(action)) {
                    if (chosenTarget == null) {
                        Map<String, Object> proposed = castMap(candidate.get("proposed"));
                        String existingTarget = String.valueOf(proposed.get("entityId"));
                        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM eam_asset WHERE org_id = ? AND id = ?)", Boolean.class, org, existingTarget))) {
                            chosenTarget = existingTarget;
                        } else {
                            effective = "CREATE";
                        }
                    }
                } else if ("ACCEPT".equals(action)) {
                    effective = "CREATE".equals(candidate.get("action")) ? "CREATE" : "REUSE";
                }
                applyCandidateDecision(actor, batch, candidate, effective, chosenTarget, reason, null);
            }
        } else if (List.of("ER08", "ER10", "ER09").contains(rule) && "SKIP".equals(action) && candidateId != null) {
            Map<String, Object> candidate = jdbc.query("SELECT * FROM eam_er_candidate WHERE org_id = ? AND id = ?", (rs, row) -> candidateView(rs), org, candidateId).stream().findFirst().orElse(null);
            if (candidate != null) applyCandidateDecision(actor, batch, candidate, "SKIP", null, reason, null);
        }
        jdbc.update("""
                UPDATE eam_er_issue SET state = 'RESOLVED', resolution_json = ?, resolved_by = ?, resolved_at = ?
                WHERE org_id = ? AND id = ?
                """, data.encode(Map.of("action", effective, "reason", reason)), actor.id(), now(), org, issue.get("id"));
        jdbc.update("INSERT INTO eam_er_decision (id, org_id, batch_id, candidate_id, issue_id, action, reason, actor_id, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id(), org, batch.id(), candidateId, issue.get("id"), effective, truncate(reason, 1900), actor.id(), now());
    }

    private void applyCandidateDecision(CurrentUser actor, Batch batch, Map<String, Object> candidate, String action, String targetId, String reason, String note) {
        String org = batch.orgId();
        String candidateId = String.valueOf(candidate.get("id"));
        String kind = String.valueOf(candidate.get("kind"));
        String state = "ACCEPTED";
        String graphAction = String.valueOf(candidate.get("action"));
        String chosen = candidate.get("targetId") == null ? null : String.valueOf(candidate.get("targetId"));
        if ("SKIP".equals(action)) {
            state = "SKIPPED";
            graphAction = "SKIP";
        } else if ("BIND".equals(action)) {
            if (targetId == null || !Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM eam_asset WHERE org_id = ? AND id = ?)", Boolean.class, org, targetId))) {
                throw error(UNPROCESSABLE_ENTITY, "绑定目标资产不存在于当前机构正式基线");
            }
            chosen = targetId;
            graphAction = "REUSE";
            if ("ENTITY".equals(kind)) {
                jdbc.update("""
                        INSERT INTO eam_er_mapping_rule (id, org_id, source_set, kind, source_key, target_id, confirmed_by, confirmed_at)
                        VALUES (?, ?, ?, 'ENTITY', ?, ?, ?, ?)
                        ON CONFLICT (org_id, source_set, kind, source_key) DO UPDATE SET target_id = EXCLUDED.target_id, confirmed_by = EXCLUDED.confirmed_by, confirmed_at = EXCLUDED.confirmed_at
                        """, id(), org, batch.sourceSet(), String.valueOf(candidate.get("stableKey")), chosen, actor.id(), now());
            }
        } else if ("CREATE".equals(action)) {
            graphAction = "CREATE";
            if (chosen == null) {
                Map<String, Object> proposed = castMap(candidate.get("proposed"));
                chosen = proposed.get("entityId") == null ? null : String.valueOf(proposed.get("entityId"));
            }
        } else if ("REUSE".equals(action)) {
            graphAction = "REUSE";
            if (targetId != null) chosen = targetId;
        } else if ("ACCEPT".equals(action) || "KEEP".equals(action)) {
            // keep recommended graphAction
        } else {
            throw error(BAD_REQUEST, "不支持的裁决动作：" + action);
        }
        if ("ENTITY".equals(kind) && "REUSE".equals(graphAction) && (chosen == null || !Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM eam_asset WHERE org_id = ? AND id = ?)", Boolean.class, org, chosen)))) {
            throw error(UNPROCESSABLE_ENTITY, "复用目标必须是当前正式资产");
        }
        Integer targetVersion = candidate.get("targetVersion") == null ? null : ((Number) candidate.get("targetVersion")).intValue();
        if (chosen != null && !"SKIPPED".equals(state)) {
            targetVersion = jdbc.query("SELECT current_version FROM eam_asset WHERE org_id = ? AND id = ?",
                    (rs, row) -> rs.getInt(1), org, chosen).stream().findFirst().orElse(targetVersion);
        }
        jdbc.update("""
                UPDATE eam_er_candidate SET action = ?, state = ?, target_id = ?, target_version = ?, revision = revision + 1, updated_at = ?
                WHERE org_id = ? AND id = ?
                """, graphAction, state, chosen, targetVersion, now(), org, candidateId);
        jdbc.update("INSERT INTO eam_er_decision (id, org_id, batch_id, candidate_id, action, reason, actor_id, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                id(), org, batch.id(), candidateId, action, truncate(reason, 1900), actor.id(), now());
    }

    private Map<String, Object> issueMap(ResultSet rs) throws SQLException {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", rs.getString("id"));
        map.put("ruleCode", rs.getString("rule_code"));
        map.put("candidateId", rs.getString("candidate_id"));
        map.put("severity", rs.getString("severity"));
        return map;
    }

    private void revalidate(CurrentUser actor, String batchId) {
        String org = actor.orgId();
        int open = jdbc.queryForObject("SELECT COUNT(*) FROM eam_er_issue WHERE org_id = ? AND batch_id = ? AND state = 'OPEN'", Integer.class, org, batchId);
        int errors = jdbc.queryForObject("SELECT COUNT(*) FROM eam_er_issue WHERE org_id = ? AND batch_id = ? AND state = 'OPEN' AND severity = 'ERROR'", Integer.class, org, batchId);
        int total = jdbc.queryForObject("SELECT COUNT(*) FROM eam_er_issue WHERE org_id = ? AND batch_id = ?", Integer.class, org, batchId);
        String state = open == 0 ? "READY" : "NEEDS_DECISION";
        jdbc.update("UPDATE eam_er_import SET state = ?, issue_count = ?, error_count = ?, phase = 'VALIDATE', revision = revision + 1, updated_at = ? WHERE org_id = ? AND id = ?",
                state, total, errors, now(), org, batchId);
    }

    @Transactional
    public Map<String, Object> action(CurrentUser actor, String batchId, Map<String, Object> body) {
        if (!List.of("ADMIN", "DESIGNER").contains(actor.role())) throw error(FORBIDDEN, "当前账号不能操作 ER 导入批次");
        Batch batch = batch(actor.orgId(), batchId);
        String action = body.get("action") == null ? "" : String.valueOf(body.get("action")).strip().toUpperCase(Locale.ROOT);
        if ("CANCEL".equals(action)) {
            if (List.of("PUBLISHED", "IN_REVIEW").contains(batch.state())) throw error(CONFLICT, "当前阶段不能取消");
            jdbc.update("UPDATE eam_er_import SET state = 'CANCELLED', updated_at = ? WHERE id = ?", now(), batch.id());
            return detail(actor, batchId);
        }
        if ("REBASE".equals(action)) {
            String baseline = data.baseline(actor.orgId(), true);
            if (List.of("PUBLISHED", "IN_REVIEW").contains(batch.state())) throw error(CONFLICT, "已提交或已发布批次不能重选基线");
            jdbc.update("UPDATE eam_er_import SET base_baseline_id = ?, state = 'FAILED', phase = 'PARSE', error_message = '基线已变化，请重试解析', revision = revision + 1, updated_at = ? WHERE id = ?",
                    baseline, now(), batch.id());
            executor.submit(() -> runBatch(batchId));
            return detail(actor, batchId);
        }
        if ("RETRY".equals(action)) {
            if (List.of("PUBLISHED", "NO_CHANGE", "IN_REVIEW").contains(batch.state())) throw error(CONFLICT, "当前状态无需重试");
            jdbc.update("UPDATE eam_er_import SET state = 'PROCESSING', phase = 'PARSE', error_message = NULL, updated_at = ? WHERE id = ?", now(), batch.id());
            executor.submit(() -> runBatch(batchId));
            return detail(actor, batchId);
        }
        if ("VALIDATE".equals(action)) {
            revalidate(actor, batch.id());
            return detail(actor, batchId);
        }
        if ("SUBMIT".equals(action)) return submit(actor, batch, body);
        throw error(BAD_REQUEST, "不支持的批次动作：" + action);
    }

    @Transactional
    protected Map<String, Object> submit(CurrentUser actor, Batch batch, Map<String, Object> body) {
        String org = batch.orgId();
        if (!"READY".equals(batch.state())) throw error(UNPROCESSABLE_ENTITY, "存在未解决的质量问题或批次尚未就绪，不能提交");
        String current = data.baseline(org, true);
        if (!Objects.equals(current, batch.baseBaselineId())) {
            jdbc.update("UPDATE eam_er_import SET state = 'CONFLICT', error_message = '参考基线已变化，请重新匹配', revision = revision + 1, updated_at = ? WHERE id = ?", now(), batch.id());
            throw error(CONFLICT, "参考基线已变化，请重新匹配后再提交");
        }
        List<Map<String, Object>> candidates = jdbc.query("SELECT * FROM eam_er_candidate WHERE org_id = ? AND batch_id = ? ORDER BY kind, stable_key",
                (rs, row) -> candidateView(rs), org, batch.id());
        for (Map<String, Object> candidate : candidates) {
            if ("NEEDS_DECISION".equals(candidate.get("state"))) throw error(UNPROCESSABLE_ENTITY, "仍有候选记录等待人工裁决");
            if ("MAPPING".equals(candidate.get("kind")) && !"ACCEPTED".equals(candidate.get("state"))) continue;
        }
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("batchId", batch.id());
        snapshot.put("baseBaselineId", batch.baseBaselineId());
        snapshot.put("sourceSet", batch.sourceSet());
        snapshot.put("candidates", candidates);
        String encoded = data.encode(snapshot);
        String digest = sha256(encoded.getBytes(StandardCharsets.UTF_8));
        int round = batch.roundNumber() + 1;
        jdbc.update("""
                UPDATE eam_er_import SET state = 'IN_REVIEW', phase = 'REVIEW', snapshot_json = ?, snapshot_digest = ?,
                    round_number = ?, revision = revision + 1, updated_at = ? WHERE id = ?
                """, encoded, digest, round, now(), batch.id());
        data.audit(actor, "ER_IMPORT_SUBMITTED", "ER_IMPORT", batch.id(), Map.of("round", round, "digest", digest, "candidates", candidates.size()));
        Map<String, Object> result = detail(actor, batch.id());
        result.put("roundNumber", round);
        result.put("snapshotDigest", digest);
        return result;
    }

    @Transactional
    public Map<String, Object> review(CurrentUser actor, String batchId, Map<String, Object> body) {
        if (!"REVIEWER".equals(actor.role())) throw error(FORBIDDEN, "只有独立评审人可以审批 ER 批次");
        Batch batch = batch(actor.orgId(), batchId);
        if (actor.id().equals(batch.creatorId())) throw error(FORBIDDEN, "批次创建人不能审批本人提交的 ER 批次");
        if (!"IN_REVIEW".equals(batch.state())) throw error(CONFLICT, "当前批次不在待评审状态：" + batch.state());
        String decision = body.get("decision") == null ? "" : String.valueOf(body.get("decision")).strip().toUpperCase(Locale.ROOT);
        if (!List.of("APPROVE", "RETURN").contains(decision)) throw error(BAD_REQUEST, "评审决定必须为 APPROVE 或 RETURN");
        String digest = body.get("digest") == null ? null : String.valueOf(body.get("digest"));
        if (digest != null && !digest.isBlank() && !digest.equals(batch.snapshotDigest())) throw error(CONFLICT, "提交快照摘要不一致，请刷新后复核");
        String comment = body.get("comment") == null ? "" : truncate(String.valueOf(body.get("comment")), 1900);
        jdbc.update("INSERT INTO eam_er_review (id, org_id, batch_id, round_number, reviewer_id, decision, digest, comment, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id(), batch.orgId(), batch.id(), batch.roundNumber(), actor.id(), decision, batch.snapshotDigest(), comment, now());
        if ("RETURN".equals(decision)) {
            jdbc.update("UPDATE eam_er_import SET state = 'RETURNED', phase = 'REVIEW', revision = revision + 1, updated_at = ? WHERE id = ?", now(), batch.id());
            data.audit(actor, "ER_IMPORT_RETURNED", "ER_IMPORT", batch.id(), Map.of("round", batch.roundNumber(), "comment", comment));
            return detail(actor, batchId);
        }
        publish(actor, batch, comment);
        return detail(actor, batchId);
    }

    private void publish(CurrentUser actor, Batch batch, String comment) {
        String org = batch.orgId();
        String current = data.baseline(org, true);
        if (!Objects.equals(current, batch.baseBaselineId())) {
            jdbc.update("UPDATE eam_er_import SET state = 'CONFLICT', phase = 'RELEASE', error_message = ?, revision = revision + 1, updated_at = ? WHERE id = ?",
                    "参考基线已变化，请重新基于最新基线匹配", now(), batch.id());
            data.audit(actor, "ER_IMPORT_CONFLICT", "ER_IMPORT", batch.id(), Map.of("reason", "REFERENCE_BASELINE_CHANGED", "currentBaseline", current));
            return;
        }
        // Existing release idempotency.
        List<String> released = jdbc.query("SELECT baseline_id FROM eam_er_release WHERE org_id = ? AND batch_id = ? AND round_number = ?",
                (rs, row) -> rs.getString(1), org, batch.id(), batch.roundNumber());
        if (!released.isEmpty()) {
            jdbc.update("UPDATE eam_er_import SET state = 'PUBLISHED', published_baseline_id = ? WHERE id = ?", released.get(0), batch.id());
            return;
        }
        Map<String, Object> snapshot = parseMap(batch.snapshotJson());
        List<Map<String, Object>> candidates = new ArrayList<>();
        for (Object raw : (List<?>) snapshot.getOrDefault("candidates", List.of())) candidates.add(castMap(raw));

        // Resolve candidate entity operations; only newly confirmed entities create formal asset rows.
        Map<String, String> entityTarget = new HashMap<>();
        Set<String> changedAssetIds = new LinkedHashSet<>();
        List<Object[]> newAssetRows = new ArrayList<>();
        List<Object[]> newVersionRows = new ArrayList<>();
        OffsetDateTime ts = now();
        for (Map<String, Object> candidate : candidates) {
            if (!"ENTITY".equals(candidate.get("kind")) || !"ACCEPTED".equals(candidate.get("state"))) continue;
            Map<String, Object> proposed = castMap(candidate.get("proposed"));
            String entityId = candidate.get("targetId") == null || String.valueOf(candidate.get("targetId")).isBlank()
                    ? String.valueOf(proposed.get("entityId")) : String.valueOf(candidate.get("targetId"));
            String title = String.valueOf(candidate.get("name"));
            entityTarget.put(String.valueOf(candidate.get("stableKey")), entityId);
            boolean exists = Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM eam_asset WHERE org_id = ? AND id = ?)", Boolean.class, org, entityId));
            if (exists) continue;
            String action = String.valueOf(candidate.get("action"));
            if (!List.of("CREATE", "REUSE").contains(action)) continue;
            if ("REUSE".equals(action)) throw error(CONFLICT, "复用实体不存在于正式资产：" + entityId);
            String code = proposed.get("code") == null ? null : String.valueOf(proposed.get("code"));
            if (code == null || Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM eam_asset WHERE org_id = ? AND domain = 'BUSINESS' AND code = ?)", Boolean.class, org, code))) {
                code = freeCode("ER_E_" + shortHash(entityId, 8).toUpperCase(Locale.ROOT), "BUSINESS", new HashSet<>());
            }
            Map<String, Object> attrs = proposed.get("attributes") == null ? Map.of("description", "来源：Drawio ER图", "source", "ER_IMPORT")
                    : new LinkedHashMap<>(castMap(proposed.get("attributes")));
            attrs.putIfAbsent("description", "来源：Drawio ER图");
            attrs.putIfAbsent("source", "ER_IMPORT");
            newAssetRows.add(new Object[]{entityId, org, "BUSINESS", "ENTITY", code, 1});
            newVersionRows.add(new Object[]{org, entityId, 1, title, data.encode(attrs), ts});
            changedAssetIds.add(entityId);
        }

        Map<String, Object[]> changedEr = new LinkedHashMap<>();
        Map<String, String> objectIds = new LinkedHashMap<>();
        for (Map<String, Object> candidate : candidates) {
            String kind = String.valueOf(candidate.get("kind"));
            if ("ENTITY".equals(kind)) continue;
            if (!"ACCEPTED".equals(candidate.get("state"))) continue;
            if (List.of("UNCHANGED", "REUSE", "SKIP").contains(String.valueOf(candidate.get("action")))) continue;
            Map<String, Object> proposed = castMap(candidate.get("proposed"));
            if ("MAPPING".equals(kind)) {
                if (!"ACCEPTED".equals(candidate.get("state"))) continue;
            }
            // entity ids for new entities already deterministic; refresh in case bound an existing asset.
            String targetId = candidate.get("targetId") == null ? null : String.valueOf(candidate.get("targetId"));
            String stableKey = String.valueOf(candidate.get("stableKey"));
            String objectKind = kind;
            String ownerId = null;
            String objectTargetId = null;
            if ("DIAGRAM".equals(kind)) {
                objectTargetId = targetId;
            } else if ("ATTRIBUTE".equals(kind)) {
                ownerId = proposed.get("entityId") == null ? null : String.valueOf(proposed.get("entityId"));
                String attrName = ErParser.norm(String.valueOf(proposed.get("name")));
                stableKey = ownerId + "|ATTR|" + attrName;
            } else if ("KEY".equals(kind)) {
                ownerId = proposed.get("entityId") == null ? null : String.valueOf(proposed.get("entityId"));
                List<String> attrs = stringList(proposed.get("attributes"));
                stableKey = ownerId + "|KEY|" + proposed.get("keyKind") + "|" + String.join(",", attrs.stream().map(ErParser::norm).toList());
            } else if ("RELATION".equals(kind)) {
                ownerId = proposed.get("sourceId") == null ? null : String.valueOf(proposed.get("sourceId"));
                objectTargetId = proposed.get("targetId") == null ? null : String.valueOf(proposed.get("targetId"));
            }
            Map<String, Object> existing = jdbc.query("SELECT id, current_version FROM eam_er_object WHERE org_id = ? AND kind = ? AND stable_key = ?",
                    (rs, row) -> Map.<String, Object>of("id", rs.getString("id"), "current_version", rs.getInt("current_version")),
                    org, objectKind, truncate(stableKey, 480)).stream().findFirst().orElse(null);
            String objectId;
            int nextVersion;
            if (existing != null) {
                objectId = String.valueOf(existing.get("id"));
                int currentVersion = ((Number) existing.get("current_version")).intValue();
                List<String> hashes = jdbc.query("SELECT payload_hash, payload_json FROM eam_er_version WHERE org_id = ? AND object_id = ? ORDER BY version_no DESC LIMIT 1",
                        (rs, row) -> rs.getString("payload_hash") + "\u0000" + row, org, objectId);
                String latestHash = hashes.isEmpty() ? "" : hashes.get(0).split("\u0000", 2)[0];
                if (latestHash.equals(candidate.get("contentHash"))) {
                    // Still ensure the selected version is in the new baseline.
                    objectIds.put(kind + "|" + candidate.get("id"), objectId + "@" + currentVersion);
                    continue;
                }
                nextVersion = currentVersion + 1;
                jdbc.update("UPDATE eam_er_object SET current_version = ?, owner_id = ?, target_id = ? WHERE org_id = ? AND id = ?",
                        nextVersion, ownerId, objectTargetId, org, objectId);
            } else {
                objectId = id();
                nextVersion = 1;
                jdbc.update("INSERT INTO eam_er_object (id, org_id, kind, stable_key, owner_id, target_id, current_version, created_at) VALUES (?, ?, ?, ?, ?, ?, 1, ?)",
                        objectId, org, objectKind, truncate(stableKey, 480), ownerId, objectTargetId, ts);
            }
            String payloadJson = data.encode(proposed);
            String payloadHash = contentHash(proposed);
            jdbc.update("""
                    INSERT INTO eam_er_version (org_id, object_id, version_no, name, payload_json, payload_hash, batch_id, status, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?)
                    """, org, objectId, nextVersion, truncate(String.valueOf(candidate.get("name")), 390), payloadJson, payloadHash, batch.id(), ts);
            changedEr.put(objectKind + "|" + objectId, new Object[]{objectKind, objectId, nextVersion});
            objectIds.put(kind + "|" + candidate.get("id"), objectId + "@" + nextVersion);
        }
        // Fill member rows for new assets with new baseline id later.
        if (newAssetRows.isEmpty() && changedEr.isEmpty()) {
            jdbc.update("UPDATE eam_er_import SET state = 'NO_CHANGE', phase = 'RELEASE', published_baseline_id = ?, revision = revision + 1, updated_at = ? WHERE id = ?",
                    current, now(), batch.id());
            jdbc.update("INSERT INTO eam_er_release (id, org_id, batch_id, round_number, digest, baseline_id, stats_json, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    id(), org, batch.id(), batch.roundNumber(), batch.snapshotDigest(), current, data.encode(Map.of("changedAssets", 0, "changedEr", 0)), now());
            return;
        }
        String baseline = id();
        int sequence = current == null ? 1 : 1 + jdbc.queryForObject("SELECT sequence_number FROM eam_baseline WHERE org_id = ? AND id = ?", Integer.class, org, current);
        jdbc.update("INSERT INTO eam_baseline (id, org_id, sequence_number, previous_id, created_at) VALUES (?, ?, ?, ?, ?)", baseline, org, sequence, current, ts);
        for (Object[] row : newAssetRows) jdbc.update("INSERT INTO eam_asset (id, org_id, domain, asset_type, code, current_version) VALUES (?, ?, ?, ?, ?, ?)", row);
        for (Object[] row : newVersionRows) jdbc.update("INSERT INTO eam_asset_version (org_id, asset_id, version_number, asset_name, status, attributes_json, created_at) VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?)", row);
        if (current != null) {
            jdbc.update("""
                    INSERT INTO eam_baseline_member (org_id, baseline_id, asset_id, version_number)
                    SELECT org_id, ?, asset_id, version_number FROM eam_baseline_member
                    WHERE org_id = ? AND baseline_id = ?
                    """, baseline, org, current);
            jdbc.update("""
                    INSERT INTO eam_er_baseline_member (org_id, baseline_id, object_kind, object_id, version_no)
                    SELECT org_id, ?, object_kind, object_id, version_no FROM eam_er_baseline_member
                    WHERE org_id = ? AND baseline_id = ?
                    """, baseline, org, current);
        }
        for (String assetId : changedAssetIds) {
            jdbc.update("DELETE FROM eam_baseline_member WHERE org_id = ? AND baseline_id = ? AND asset_id = ?", org, baseline, assetId);
            jdbc.update("INSERT INTO eam_baseline_member (org_id, baseline_id, asset_id, version_number) VALUES (?, ?, ?, 1)", org, baseline, assetId);
        }
        for (Object[] row : changedEr.values()) {
            jdbc.update("DELETE FROM eam_er_baseline_member WHERE org_id = ? AND baseline_id = ? AND object_kind = ? AND object_id = ?", org, baseline, row[0], row[1]);
            jdbc.update("""
                    INSERT INTO eam_er_baseline_member (org_id, baseline_id, object_kind, object_id, version_no)
                    VALUES (?, ?, ?, ?, ?)
                    """, org, baseline, row[0], row[1], row[2]);
        }
        jdbc.update("UPDATE eam_org_scope SET current_baseline_id = ? WHERE org_id = ?", baseline, org);
        jdbc.update("UPDATE eam_er_import SET state = 'PUBLISHED', phase = 'RELEASE', published_baseline_id = ?, revision = revision + 1, updated_at = ? WHERE id = ?",
                baseline, now(), batch.id());
        jdbc.update("INSERT INTO eam_model_release (id, org_id, batch_id, baseline_id, model_key, scope_key, package_version, stats_json, created_at) VALUES (?, ?, ?, ?, 'ENTITY_ER', ?, ?, ?, ?)",
                id(), org, batch.id(), baseline, batch.sourceSet(), batch.packageVersion(),
                data.encode(Map.of("diagrams", countKind(candidates, "DIAGRAM"), "attributes", countKind(candidates, "ATTRIBUTE"),
                        "keys", countKind(candidates, "KEY"), "relations", countKind(candidates, "RELATION"))), now());
        jdbc.update("INSERT INTO eam_er_release (id, org_id, batch_id, round_number, digest, baseline_id, stats_json, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                id(), org, batch.id(), batch.roundNumber(), batch.snapshotDigest(), baseline,
                data.encode(Map.of("changedAssets", changedAssetIds.size(), "changedEr", changedEr.size(), "sequence", sequence)), now());
        data.audit(actor, "ER_IMPORT_PUBLISHED", "BASELINE", baseline, Map.of("batchId", batch.id(), "changedAssets", changedAssetIds.size(),
                "changedEr", changedEr.size(), "comment", comment));
        data.outbox(org, "ERImportPublished", batch.id(), batch.roundNumber(), Map.of("batchId", batch.id(), "baselineId", baseline));
    }

    private static int countKind(List<Map<String, Object>> candidates, String kind) {
        return (int) candidates.stream().filter(c -> kind.equals(c.get("kind")) && !"SKIPPED".equals(c.get("state"))).count();
    }

    // Manual ER drafts for P1 editing and mappings; they reuse the review/publish workflow.
    @Transactional
    public Map<String, Object> createDraft(CurrentUser actor, Map<String, Object> body) {
        if (!List.of("ADMIN", "DESIGNER").contains(actor.role())) throw error(FORBIDDEN, "当前账号不能维护 ER 草稿");
        String org = actor.orgId();
        String kind = body.get("kind") == null ? "DIAGRAM" : String.valueOf(body.get("kind")).strip().toUpperCase(Locale.ROOT);
        if (!List.of("DIAGRAM", "MAPPING", "ATTRIBUTE", "KEY", "RELATION").contains(kind)) throw error(BAD_REQUEST, "不支持的 ER 草稿类型");
        String baseline = data.baseline(org, true);
        String batchId = id();
        Map<String, Object> proposed = body.get("payload") instanceof Map<?, ?> map ? castMap(map) : new LinkedHashMap<>();
        String stableKey = body.get("stableKey") == null ? String.valueOf(proposed.getOrDefault("stableKey", kind + "|" + id())) : String.valueOf(body.get("stableKey"));
        String name = body.get("name") == null ? String.valueOf(proposed.getOrDefault("name", kind + " 草稿")) : String.valueOf(body.get("name"));
        jdbc.update("""
                INSERT INTO eam_er_import (id, org_id, source_set, package_version, reason, mode, creator_id, base_baseline_id,
                    state, phase, revision, file_count, page_count, card_count, field_count, edge_count, issue_count, error_count,
                    created_at, updated_at) VALUES (?, ?, '人工维护', '草稿', ?, 'MANUAL', ?, ?, 'READY', 'MANUAL', 1, 0, 0, 0, 0, 0, 0, 0, ?, ?)
                """, batchId, org, body.getOrDefault("reason", "人工维护ER图纸"), actor.id(), baseline, now(), now());
        Map<String, Object> old = jdbc.query("""
                SELECT o.id, o.current_version FROM eam_er_object o JOIN eam_er_baseline_member m ON m.org_id = o.org_id AND m.object_id = o.id AND m.baseline_id = ?
                WHERE o.org_id = ? AND o.kind = ? AND o.stable_key = ?
                """, (rs, row) -> Map.<String, Object>of("id", rs.getString("id"), "version", rs.getInt("current_version")), baseline, org, kind, truncate(stableKey, 480))
                .stream().findFirst().orElse(null);
        String candidateId = id();
        String hash = contentHash(proposed);
        String action = old == null ? "CREATE" : "UPDATE";
        jdbc.update("""
                INSERT INTO eam_er_candidate (id, org_id, batch_id, kind, stable_key, name, target_id, target_version, action, state,
                    revision, source_json, proposed_json, content_hash, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACCEPTED', 1, ?, ?, ?, ?, ?)
                """, candidateId, org, batchId, kind, truncate(stableKey, 480), truncate(name, 390), old == null ? null : old.get("id"),
                old == null ? null : old.get("version"), action, data.encode(Map.of("manual", true, "actorId", actor.id())),
                data.encode(proposed), hash, now(), now());
        var result = detail(actor, batchId);
        result.put("candidateId", candidateId);
        return result;
    }

    @Transactional
    public Map<String, Object> patchDraft(CurrentUser actor, String batchId, String candidateId, Map<String, Object> body) {
        if (!List.of("ADMIN", "DESIGNER").contains(actor.role())) throw error(FORBIDDEN, "当前账号不能编辑 ER 草稿");
        Batch batch = batch(actor.orgId(), batchId);
        if (!"MANUAL".equals(batch.mode()) || !"READY".equals(batch.state())) throw error(CONFLICT, "只有人工 ER 草稿在编辑状态下可以修改");
        Integer revision = body.get("revision") == null ? null : ((Number) body.get("revision")).intValue();
        if (revision != null && revision != batch.revision()) throw error(PRECONDITION_FAILED, "草稿修订已变化，请刷新后重试");
        Map<String, Object> candidate = jdbc.query("SELECT * FROM eam_er_candidate WHERE org_id = ? AND batch_id = ? AND id = ?",
                (rs, row) -> candidateView(rs), actor.orgId(), batchId, candidateId).stream().findFirst().orElseThrow(() -> error(NOT_FOUND, "候选不存在"));
        Map<String, Object> proposed = body.get("payload") instanceof Map<?, ?> map ? castMap(map) : castMap(candidate.get("proposed"));
        jdbc.update("UPDATE eam_er_candidate SET proposed_json = ?, content_hash = ?, name = ?, revision = revision + 1, updated_at = ? WHERE org_id = ? AND id = ?",
                data.encode(proposed), contentHash(proposed), body.get("name") == null ? candidate.get("name") : String.valueOf(body.get("name")), now(), actor.orgId(), candidateId);
        jdbc.update("UPDATE eam_er_import SET revision = revision + 1, updated_at = ? WHERE id = ?", now(), batchId);
        return detail(actor, batchId);
    }

    // Helpers and logging
    record Download(String fileName, Path path) {}

    Download downloadFile(CurrentUser actor, String batchId, String fileId) {
        Batch batch = batch(actor.orgId(), batchId);
        var rows = jdbc.queryForList("SELECT file_name, storage_key FROM eam_er_file WHERE org_id = ? AND batch_id = ? AND id = ?", batch.orgId(), batch.id(), fileId);
        if (rows.isEmpty()) throw error(NOT_FOUND, "源文件不存在");
        Path path = root.resolve(String.valueOf(rows.get(0).get("storage_key"))).normalize();
        if (!path.startsWith(root) || !Files.exists(path)) throw error(NOT_FOUND, "源文件不可用");
        return new Download(String.valueOf(rows.get(0).get("file_name")), path);
    }

    private Map<String, Object> existingBaselineOrFail(String org, String baselineId) {
        return Map.of();
    }

    String contentHash(Object value) {
        try {
            var mapper = data.json.copy();
            mapper.configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
            return sha256(mapper.writeValueAsBytes(value));
        } catch (Exception ex) {
            throw new IllegalStateException("无法计算ER内容摘要", ex);
        }
    }

    static String sha256(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            StringBuilder builder = new StringBuilder();
            for (byte value : digest.digest(bytes)) builder.append(String.format("%02x", value));
            return builder.toString();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    static String shortHash(String value, int length) {
        return sha256(value.getBytes(StandardCharsets.UTF_8)).substring(0, Math.min(length, 64));
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    private static int number(Object value) {
        return value instanceof Number n ? n.intValue() : 0;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : new LinkedHashMap<>();
    }

    private static List<String> stringList(Object value) {
        List<String> result = new ArrayList<>();
        if (value instanceof List<?> list) for (Object item : list) result.add(String.valueOf(item));
        return result;
    }

    private static Map<String, Object> mapOfNonNull(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) map.put(String.valueOf(pairs[i]), pairs[i + 1]);
        return map;
    }
}
