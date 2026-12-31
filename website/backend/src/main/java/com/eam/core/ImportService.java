package com.eam.core;

import static com.eam.core.CoreData.error;
import static com.eam.core.CoreData.now;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.FORBIDDEN;
import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY;

import com.eam.core.CoreData.Asset;
import com.eam.core.CoreData.Relation;
import com.eam.security.Access.CurrentUser;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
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
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
class ImportService {
    private static final String SCHEMA = "consulting-v1";
    private static final List<String> HEADER_WORDS = List.of("序号", "名称", "编码", "编号", "流程", "级别", "层级", "分类", "领域",
            "干系人", "活动", "任务", "实体", "关系", "需求", "能力", "产品", "客户", "渠道", "合作方", "目的", "定义", "范围",
            "主题", "负责人", "操作", "PDS", "CPCP", "价值流", "事件", "角色");

    private final CoreData data;
    private final JdbcTemplate jdbc;
    private final Path root;

    ImportService(CoreData data, @Value("${eam.import-dir:}") String directory) {
        this.data = data;
        this.jdbc = data.jdbc;
        this.root = resolveRoot(directory);
    }

    private static Path resolveRoot(String configured) {
        Path preferred = (configured == null || configured.isBlank() ? Path.of("./data/imports") : Path.of(configured)).toAbsolutePath().normalize();
        try {
            Files.createDirectories(preferred);
            if (Files.isWritable(preferred)) return preferred;
        } catch (IOException ignored) {
        }
        Path fallback = Path.of(System.getProperty("java.io.tmpdir"), "eam-imports").toAbsolutePath().normalize();
        try {
            Files.createDirectories(fallback);
        } catch (IOException ignored) {
        }
        return fallback;
    }

    record BatchRow(String id, String orgId, String sourceSet, String packageVersion, String mode, String topic,
                    String scopeKey, String reason, String creatorId, String baseBaselineId, String state, String phase,
                    int revision, String packageHash, int fileCount, int slideCount, int sheetCount, int itemCount,
                    int linkCount, int issueCount, int errorCount, String statsJson, String publishedBaselineId,
                    String errorMessage, OffsetDateTime createdAt, OffsetDateTime updatedAt) {}

    static final class Work {
        String id, assetId, type, prefix, name, code, topic, template, sourceKey, scopeKey, parentRef, level;
        String fileId, sheetId, sourceRowId, sourceAction;
        int rowNo;
        Map<String, String> raw = new LinkedHashMap<>();
        Map<String, Object> attrs = new LinkedHashMap<>();
        String state = "READY", action = "NEW", issueState = "";
        boolean dataRow = true;
        Integer baseVersion;
        Map<String, Object> before;
    }

    static final class LinkWork {
        String id, sourceItemId, targetItemId, targetId, targetRef, relationKey, relationType, sourceRelationId,
                relationName, rawType, metadataJson, sourceLoc, state = "READY";
    }

    static final class RelDef {
        String id, name, type, description, constraint, rule, rawType;
    }

    static final class Ctx {
        String orgId, batchId, sourceSet, topicOverride, scopeKey;
        Map<String, Work> itemsById = new LinkedHashMap<>();
        Map<String, List<Work>> byTypeName = new HashMap<>();
        Map<String, List<Work>> byType = new HashMap<>();
        List<LinkWork> links = new ArrayList<>();
        Map<String, Integer> issueCounter = new LinkedHashMap<>();
        List<Map<String, Object>> slideTexts = new ArrayList<>();
        Set<String> codes = new HashSet<>();
        Map<String, String> taskL3Names = new HashMap<>();
        Map<String, Asset> existingByCode = new HashMap<>();
        Map<String, List<Asset>> existingByName = new HashMap<>();
        List<Object[]> issues = new ArrayList<>();
        int sheetCount, slideCount, fileCount, rowCount;
    }

    // ---------------------------------------------------------------- upload & batch

    @Transactional
    public Map<String, Object> create(CurrentUser actor, MultipartFile[] files, String sourceSet, String packageVersion,
                                      String mode, String topic, String reason) {
        if (files == null || files.length == 0) {
            throw error(BAD_REQUEST, "至少上传一个文件");
        }
        String org = actor.orgId();
        String batchId = UUID.randomUUID().toString();
        String baseBaseline = data.baseline(org, true);
        String cleanReason = reason == null || reason.isBlank() ? "咨询成果导入" : reason.strip();
        String version = packageVersion == null || packageVersion.isBlank() ? "未标注版本" : packageVersion.strip();
        String set = sourceSet == null || sourceSet.isBlank() ? "高阶模型" : sourceSet.strip();
        String importMode = mode == null || mode.isBlank() ? "INITIAL" : mode.strip().toUpperCase(Locale.ROOT);
        String cleanTopic = topic == null || topic.isBlank() ? null : topic.strip();
        jdbc.update("""
                INSERT INTO eam_import_batch (id, org_id, source_set, package_version, mode, topic, scope_key, reason,
                    creator_id, base_baseline_id, state, phase, revision, package_hash, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'UPLOADED', 'UPLOAD', 1, NULL, ?, ?)
                """, batchId, org, set, version, importMode, cleanTopic, cleanTopic == null ? "" : cleanTopic,
                cleanReason, actor.id(), baseBaseline, now(), now());
        var ctx = new Ctx();
        ctx.orgId = org;
        ctx.batchId = batchId;
        ctx.sourceSet = set;
        ctx.topicOverride = cleanTopic;
        ctx.scopeKey = cleanTopic == null ? "" : cleanTopic;
        for (Asset asset : data.assets(org, baseBaseline, "")) {
            ctx.existingByCode.put(asset.domain() + "|" + asset.type() + "|" + asset.code().toUpperCase(Locale.ROOT), asset);
            ctx.existingByName.computeIfAbsent(asset.type() + "|" + nameKey(asset.name()), k -> new ArrayList<>()).add(asset);
        }
        List<String> digests = new ArrayList<>();
        for (MultipartFile file : files) {
            if (file.isEmpty()) continue;
            try {
                String safeName = cleanFileName(file.getOriginalFilename(), "upload");
                Path uploadDir = batchDir(org, batchId, "upload");
                Files.createDirectories(uploadDir);
                Path stored = uploadDir.resolve(UUID.randomUUID().toString());
                byte[] bytes = file.getBytes();
                Files.write(stored, bytes);
                digests.add(sha256(bytes));
                String key = safeName.toLowerCase(Locale.ROOT);
                if (key.endsWith(".7z")) {
                    expand7z(ctx, stored, digests);
                } else if (key.endsWith(".zip")) {
                    expandZip(ctx, stored, digests);
                } else {
                    registerMember(ctx, safeName, safeName, bytes, digests);
                }
            } catch (IOException ex) {
                jdbc.update("UPDATE eam_import_batch SET state = 'FAILED', phase = 'UPLOAD', error_message = ?, updated_at = ? WHERE id = ?",
                        "上传失败：" + ex.getMessage(), now(), batchId);
                throw error(BAD_REQUEST, "文件保存失败：" + ex.getMessage());
            }
        }
        String packageHash = sha256(String.join("|", digests).getBytes(StandardCharsets.UTF_8));
        jdbc.update("UPDATE eam_import_batch SET package_hash = ?, file_count = ?, revision = revision + 1, state = 'PARSING', phase = 'PARSE', updated_at = ? WHERE id = ?",
                packageHash, ctx.fileCount, now(), batchId);
        parseAll(ctx);
        return detail(actor, batchId);
    }

    private Path batchDir(String org, String batch, String sub) {
        return root.resolve(org).resolve(batch).resolve(sub).normalize();
    }

    private static String cleanFileName(String name, String fallback) {
        if (name == null || name.isBlank()) return fallback;
        String base = name.replace('\\', '/');
        int idx = base.lastIndexOf('/');
        if (idx >= 0) base = base.substring(idx + 1);
        base = base.replace("\u0000", "").replace("..", "_");
        return base.isBlank() ? fallback : base.length() > 360 ? base.substring(base.length() - 360) : base;
    }

    private void expand7z(Ctx ctx, Path archive, List<String> digests) throws IOException {
        SevenZFile seven = SevenZFile.builder().setFile(archive.toFile()).get();
        try (seven) {
            SevenZArchiveEntry entry;
            while ((entry = seven.getNextEntry()) != null) {
                if (entry.isDirectory() || entry.getSize() > 128L * 1024 * 1024) continue;
                String name = entry.getName().replace('\\', '/');
                if (name.startsWith("/") || name.contains("..")) continue;
                if (isJunk(name)) continue;
                byte[] bytes = readLimitedSevenZ(seven, entry.getSize());
                registerMember(ctx, name, cleanFileName(name, "member"), bytes, digests);
            }
        }
    }

    private void expandZip(Ctx ctx, Path archive, List<String> digests) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(archive), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                String name = entry.getName().replace('\\', '/');
                if (name.startsWith("/") || name.contains("..") || isJunk(name)) continue;
                byte[] bytes = readLimited(zip, 128L * 1024 * 1024);
                registerMember(ctx, name, cleanFileName(name, "member"), bytes, digests);
            }
        }
    }

    private static boolean isJunk(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.startsWith("__macosx/") || lower.endsWith(".ds_store") || lower.endsWith("thumbs.db") || !lower.contains(".");
    }

    private byte[] readLimitedSevenZ(SevenZFile seven, long size) throws IOException {
        long limit = 128L * 1024 * 1024;
        if (size > limit) throw new IOException("解包条目超过 128MB 上限");
        var out = new java.io.ByteArrayOutputStream(size > 0 && size < 32 * 1024 * 1024 ? (int) size : 8192);
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = seven.read(buffer, 0, buffer.length)) >= 0) {
            if (read == 0) break;
            total += read;
            if (total > limit) throw new IOException("解包条目超过 128MB 上限");
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private byte[] readLimited(InputStream input, long limit) throws IOException {
        var out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = input.read(buffer)) >= 0) {
            total += read;
            if (total > limit) {
                throw new IOException("解包条目超过 128MB 上限");
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private void registerMember(Ctx ctx, String relativePath, String fileName, byte[] bytes, List<String> digests) throws IOException {
        String fileId = UUID.randomUUID().toString();
        String media = mediaKind(fileName);
        String digest = sha256(bytes);
        if (digests != null) digests.add(digest);
        String key = ctx.orgId + "/" + ctx.batchId + "/files/" + fileId;
        Path destination = root.resolve(key).normalize();
        Files.createDirectories(destination.getParent());
        Files.write(destination, bytes);
        String folder = topicFromPath(relativePath);
        String topic = ctx.topicOverride != null ? ctx.topicOverride : folder;
        jdbc.update("""
                INSERT INTO eam_source_file (id, org_id, batch_id, relative_path, file_name, sha256, size_bytes, media_kind,
                    storage_key, topic, state, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?)
                """, fileId, ctx.orgId, ctx.batchId, relativePath, fileName, digest, (long) bytes.length, media, key, topic, now());
        ctx.fileCount++;
        switch (media) {
            case "xlsx" -> parseWorkbook(ctx, fileId, bytes, relativePath, fileName, topic);
            case "pptx" -> parsePresentation(ctx, fileId, bytes, relativePath, fileName, topic);
            default -> {
                jdbc.update("UPDATE eam_source_file SET state = 'IGNORED', error_message = '不是受支持的 XLSX/PPTX 资料，已原样归档' WHERE id = ?", fileId);
                issue(ctx, "INFO", "Q01_UNSUPPORTED_FILE", "非 Excel/PPT 资料已归档：" + relativePath, fileId, null, null, null, null, null);
            }
        }
    }

    private static String mediaKind(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".xlsx")) return "xlsx";
        if (lower.endsWith(".pptx")) return "pptx";
        if (lower.endsWith(".csv")) return "csv";
        return "other";
    }

    private static String topicFromPath(String path) {
        String normalized = path.replace('\\', '/');
        String[] parts = normalized.split("/");
        if (parts.length < 2) return null;
        String folder = parts[parts.length - 2];
        String topic = folder.replaceFirst("^\\d+[-_ ]*", "");
        if (topic.isBlank()) return null;
        return topic;
    }

    // ---------------------------------------------------------------- parse workbooks

    private void parseWorkbook(Ctx ctx, String fileId, byte[] bytes, String relativePath, String fileName, String topic) {
        String template = detectTemplate(fileName);
        try (Workbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            DataFormatter formatter = new DataFormatter(Locale.CHINA);
            int sheetTotal = 0;
            for (int s = 0; s < workbook.getNumberOfSheets(); s++) {
                Sheet sheet = workbook.getSheetAt(s);
                sheetTotal++;
                String sheetName = sheet.getSheetName();
                String mapped = resolveSheetTemplate(template, sheetName);
                String sheetId = UUID.randomUUID().toString();
                List<String> header = new ArrayList<>();
                int headerRowIdx = findHeaderRow(sheet, formatter);
                Map<Integer, Integer> mergedTop = new HashMap<>();
                for (var region : sheet.getMergedRegions()) {
                    if (region.getFirstRow() <= headerRowIdx && region.getLastRow() >= headerRowIdx) {
                        for (int c = region.getFirstColumn(); c <= region.getLastColumn(); c++) mergedTop.put(c, region.getFirstRow());
                    }
                }
                if (headerRowIdx >= 0) {
                    Row hrow = sheet.getRow(headerRowIdx);
                    int last = hrow == null ? -1 : Math.max(hrow.getLastCellNum(), 0);
                    Row prevRow = headerRowIdx > 0 ? sheet.getRow(headerRowIdx - 1) : null;
                    boolean combined = prevRow != null && headerScore(prevRow, formatter) >= 2;
                    int width = Math.max(last, combined ? Math.min(Math.max(prevRow.getLastCellNum(), 0), 80) : 0);
                    for (int c = 0; c < Math.min(width, 80); c++) {
                        String sub = normalizeHeader(cellText(hrow, c, formatter));
                        String top = combined ? normalizeHeader(cellText(prevRow, c, formatter)) : "";
                        if (top.isBlank()) {
                            header.add(sub);
                        } else if (sub.isBlank() || sub.equals(top)) {
                            header.add(top);
                        } else {
                            header.add(top + "-" + sub);
                        }
                    }
                }
                jdbc.update("""
                        INSERT INTO eam_source_sheet (id, org_id, batch_id, file_id, sheet_no, sheet_name, template_key,
                            header_row, row_count, mapped_columns_json, state, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?, 'PARSED', ?)
                        """, sheetId, ctx.orgId, ctx.batchId, fileId, s + 1, sheetName, mapped, headerRowIdx + 1,
                        data.encode(header), now());
                ctx.sheetCount++;
                int rows = 0;
                if (headerRowIdx >= 0 && !header.isEmpty()) {
                    for (int r = headerRowIdx + 1; r <= sheet.getLastRowNum(); r++) {
                        Row row = sheet.getRow(r);
                        if (row == null) continue;
                        Map<String, String> raw = new LinkedHashMap<>();
                        boolean nonEmpty = false;
                        for (int c = 0; c < header.size(); c++) {
                            String h = header.get(c);
                            String value = cellText(row, c, formatter);
                            if (value.isBlank()) continue;
                            nonEmpty = true;
                            String key = h.isBlank() ? "列" + (c + 1) : h;
                            if (raw.containsKey(key)) key = key + "_" + (c + 1);
                            raw.put(key, value);
                        }
                        if (!nonEmpty) continue;
                        rows++;
                        String rowId = UUID.randomUUID().toString();
                        String category = classifyRow(mapped, raw);
                        jdbc.update("""
                                INSERT INTO eam_source_row (id, org_id, batch_id, sheet_id, row_no, cells_json, category,
                                    disposition, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                                """, rowId, ctx.orgId, ctx.batchId, sheetId, r + 1, data.encode(raw), category,
                                "DATA".equals(category) ? "IMPORTED" : "ARCHIVED", now());
                        ctx.rowCount++;
                        handleRow(ctx, mapped, raw, topic, fileId, sheetId, rowId, r + 1);
                    }
                } else {
                    issue(ctx, "INFO", "Q01_NO_HEADER", "工作表未识别到表头，已保留原始资料：" + fileName + "/" + sheetName,
                            fileId, sheetId, null, null, null, null);
                }
                jdbc.update("UPDATE eam_source_sheet SET row_count = ?, state = 'PARSED' WHERE id = ?", rows, sheetId);
            }
            jdbc.update("UPDATE eam_source_file SET sheet_count = ?, state = 'PARSED' WHERE id = ?", sheetTotal, fileId);
        } catch (Exception ex) {
            jdbc.update("UPDATE eam_source_file SET state = 'FAILED', error_message = ? WHERE id = ?",
                    "解析失败：" + ex.getMessage(), fileId);
            issue(ctx, "ERROR", "Q01_PARSE_FAILED", "Excel 解析失败：" + fileName + " · " + ex.getMessage(), fileId, null, null, null, null, null);
        }
    }

    private static String cellText(Row row, int column, DataFormatter formatter) {
        Cell cell = row.getCell(column, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
        if (cell == null) return "";
        try {
            return formatter.formatCellValue(cell).replace("\r", "").strip();
        } catch (RuntimeException ex) {
            return "";
        }
    }

    private static int headerScore(Row row, DataFormatter formatter) {
        int nonEmpty = 0, score = 0;
        int width = Math.min(Math.max(row.getLastCellNum(), 0), 80);
        for (int c = 0; c < width; c++) {
            String text = cellText(row, c, formatter);
            if (text.isBlank()) continue;
            nonEmpty++;
            if (text.length() > 40) continue;
            for (String word : HEADER_WORDS) {
                if (text.contains(word)) {
                    score++;
                    break;
                }
            }
        }
        return nonEmpty >= 3 ? score : 0;
    }

    private static int findHeaderRow(Sheet sheet, DataFormatter formatter) {
        int bestRow = -1;
        int bestScore = 0;
        int last = Math.min(sheet.getLastRowNum(), 12);
        for (int r = sheet.getFirstRowNum(); r <= last; r++) {
            Row row = sheet.getRow(r);
            if (row == null) continue;
            int nonEmpty = 0, score = 0;
            int width = Math.min(Math.max(row.getLastCellNum(), 0), 80);
            for (int c = 0; c < width; c++) {
                String text = cellText(row, c, formatter);
                if (text.isBlank()) continue;
                nonEmpty++;
                if (text.length() > 40) continue;
                for (String word : HEADER_WORDS) {
                    if (text.contains(word)) {
                        score++;
                        break;
                    }
                }
            }
            if (nonEmpty >= 3 && score > bestScore) {
                bestScore = score;
                bestRow = r;
            }
        }
        return bestScore >= 2 ? bestRow : -1;
    }

    private static String normalizeHeader(String raw) {
        if (raw == null) return "";
        String text = raw.replace("＊", "*").replace("（", "(").replace("）", ")");
        text = text.replaceAll("\\([^)]*\\)", "");
        text = text.replace("*", "").replaceAll("\\s+", "");
        return text.strip();
    }

    private static String detectTemplate(String fileName) {
        var m = java.util.regex.Pattern.compile("(\\d+)\\.(\\d+)").matcher(fileName);
        if (m.find()) {
            return "T" + m.group(1) + "_" + m.group(2);
        }
        return "UNKNOWN";
    }

    private static String resolveSheetTemplate(String template, String sheetName) {
        String n = sheetName == null ? "" : sheetName.strip();
        return switch (template) {
            case "T2_1" -> "CAPABILITY";
            case "T2_2" -> "HIGH_REQUIREMENT";
            case "T2_4" -> n.contains("领域") ? "DOMAIN" : "NOTES";
            case "T2_5" -> n.contains("事件") ? "EVENT_SUPPLEMENT" : n.contains("干系人") ? "STAKEHOLDER" : "NOTES";
            case "T2_7" -> "VALUE_STREAM";
            case "T2_8" -> "BUSINESS_EVENT";
            case "T2_9" -> n.contains("活动") ? "ACTIVITY" : "NOTES";
            case "T2_10" -> n.contains("角色") ? "BUSINESS_ROLE" : "TASK";
            case "T2_12" -> "BUSINESS_OBJECT";
            case "T2_13" -> "ENTITY";
            case "T2_15" -> n.contains("定义") ? "REL_DEF" : n.contains("关系") ? "REL_EDGE" : "NOTES";
            case "T2_17" -> "PRODUCT";
            case "T2_22" -> n.contains("修订") ? "REVISION" : n.contains("提供明细") ? "CUSTOMER_DETAIL" : n.contains("客户") ? "MARKET_CUSTOMER" : "NOTES";
            case "T2_23" -> n.contains("渠道") ? "MARKET_CHANNEL" : "NOTES";
            case "T2_24" -> n.contains("修订") ? "REVISION" : n.contains("合作方") ? "MARKET_PARTNER" : "NOTES";
            default -> "AUX";
        };
    }

    private static String classifyRow(String template, Map<String, String> raw) {
        if (template == null || template.isBlank()) return "AUX";
        if (template.startsWith("MARKET_") || template.equals("REL_DEF") || template.equals("REL_EDGE")
                || template.equals("PRODUCT") || template.equals("TASK") || template.equals("ENTITY")
                || template.equals("BUSINESS_OBJECT") || template.equals("BUSINESS_ROLE") || template.equals("ACTIVITY")
                || template.equals("VALUE_STREAM") || template.equals("BUSINESS_EVENT") || template.equals("STAKEHOLDER")
                || template.equals("DOMAIN") || template.equals("CAPABILITY") || template.equals("HIGH_REQUIREMENT")) {
            return "DATA";
        }
        return "AUX";
    }

    // ---------------------------------------------------------------- row -> work

    private void handleRow(Ctx ctx, String template, Map<String, String> raw, String topic, String fileId,
                           String sheetId, String rowId, int rowNo) {
        if (template == null) return;
        if (template.equals("NOTES") || template.equals("AUX") || template.equals("REVISION")
                || template.equals("CUSTOMER_DETAIL") || template.equals("EVENT_SUPPLEMENT")) {
            supplement(ctx, fileId, sheetId, template, raw, rowNo);
            return;
        }
        if (template.equals("REL_DEF") || template.equals("REL_EDGE")) {
            return;
        }
        if (isInstructionRow(raw)) {
            jdbc.update("UPDATE eam_source_row SET category = 'AUX', disposition = 'INSTRUCTION' WHERE id = ?", rowId);
            return;
        }
        String name = pickName(template, raw);
        if (name == null || name.isBlank() || looksLikeInstruction(name)) {
            jdbc.update("UPDATE eam_source_row SET category = 'AUX', disposition = 'INSTRUCTION' WHERE id = ?", rowId);
            return;
        }
        Work w = new Work();
        w.id = UUID.randomUUID().toString();
        w.assetId = UUID.randomUUID().toString();
        w.name = name.strip();
        w.topic = topic;
        w.template = template;
        w.fileId = fileId;
        w.sheetId = sheetId;
        w.sourceRowId = rowId;
        w.rowNo = rowNo;
        w.raw = new LinkedHashMap<>(raw);
        w.type = typeFor(template);
        w.prefix = prefixFor(w.type, template);
        w.level = levelFor(template, raw);
        w.sourceAction = pickExact(raw, "操作");
        String sourceCode = pickCode(template, raw);
        w.scopeKey = topic == null ? "" : topic;
        w.attrs.put("raw", raw);
        w.attrs.put("topic", topic);
        String parentName = null;
        switch (template) {
            case "CAPABILITY" -> {
                w.attrs.put("level", levelLetter(w.level));
                w.attrs.put("level1Name", blankToNull(pick(raw, "一级业务能力")));
                w.attrs.put("level2Name", blankToNull(pick(raw, "二级业务能力")));
                String sourceOrder = pick(raw, "序号");
                if (sourceOrder != null && sourceOrder.matches("\\d+")) w.attrs.put("sourceOrder", Integer.parseInt(sourceOrder));
                w.attrs.put("implementationStatus", blankToNull(pick(raw, "是否实现")));
                w.attrs.put("topicText", blankToNull(pick(raw, "对应专题")));
                w.attrs.put("sourceBasis", blankToNull(pick(raw, "来源")));
                w.attrs.put("ownerDepartment", blankToNull(pick(raw, "主责部门")));
                w.attrs.put("responsibleComponentText", blankToNull(pick(raw, "责任组件")));
                w.attrs.put("responsibleActivityText", blankToNull(pick(raw, "责任活动")));
                w.attrs.put("domainName", blankToNull(pick(raw, "所属领域")));
                w.attrs.put("purpose", blankToNull(pick(raw, "目的")));
                w.attrs.put("definition", blankToNull(pick(raw, "定义")));
                w.attrs.put("scope", blankToNull(pick(raw, "范围")));
            }
            case "HIGH_REQUIREMENT" -> {
                w.attrs.put("requirementNo", sourceCode);
                w.attrs.put("description", blankToNull(pick(raw, "需求描述")));
                w.attrs.put("domainName", blankToNull(pick(raw, "业务领域")));
                w.attrs.put("relatedCapabilities", blankToNull(pick(raw, "关联能力")));
                w.attrs.put("priority", blankToNull(pick(raw, "优先级")));
                w.attrs.put("painPoint", blankToNull(pick(raw, "现状痛点")));
                w.attrs.put("proposingDepartment", blankToNull(pick(raw, "提出部门")));
                w.attrs.put("expectedOutcome", blankToNull(pick(raw, "期望目标")));
                w.attrs.put("digitalDirection", blankToNull(pick(raw, "数智化方向")));
            }
            case "DOMAIN" -> {
                w.attrs.put("domainLevelName", blankToNull(pick(raw, "业务领域层级名称", "业务领域层级", "层级名称")));
                w.attrs.put("serviceClass", blankToNull(pick(raw, "产品服务分类")));
                w.attrs.put("purpose", blankToNull(pick(raw, "目的")));
                w.attrs.put("definition", blankToNull(pick(raw, "定义")));
                w.attrs.put("scope", blankToNull(pick(raw, "范围-描述", "范围")));
                w.attrs.put("scopeInclude", blankToNull(pick(raw, "范围-包括")));
                w.attrs.put("scopeExclude", blankToNull(pick(raw, "范围-不包括")));
                w.attrs.put("capabilityText", blankToNull(pick(raw, "能力描述")));
                w.attrs.put("executiveRole", blankToNull(pick(raw, "执行角色")));
                w.attrs.put("systems", blankToNull(pick(raw, "关联系统")));
                w.attrs.put("departments", blankToNull(pick(raw, "相关部门")));
            }
            case "STAKEHOLDER" -> {
                w.attrs.put("domainName", blankToNull(pick(raw, "业务领域")));
                w.attrs.put("relationType", blankToNull(pick(raw, "关系类型")));
                w.attrs.put("purpose", blankToNull(pick(raw, "目的")));
                w.attrs.put("definition", blankToNull(pick(raw, "定义")));
                w.attrs.put("scope", blankToNull(pick(raw, "范围")));
                w.attrs.put("actualDepartment", blankToNull(pick(raw, "对应实际部门/岗位")));
            }
            case "VALUE_STREAM" -> {
                w.level = "L2";
                w.attrs.put("domainName", blankToNull(pick(raw, "业务领域")));
                w.attrs.put("streamCode", sourceCode);
                w.attrs.put("orderNo", blankToNull(pick(raw, "价值流序号")));
                w.attrs.put("streamClass", blankToNull(pick(raw, "价值流分类")));
                w.attrs.put("purpose", blankToNull(pick(raw, "价值流目的", "目的")));
                w.attrs.put("definition", blankToNull(pick(raw, "价值流定义", "定义")));
                w.attrs.put("scope", blankToNull(pick(raw, "价值流范围-描述", "范围")));
                w.attrs.put("scopeStart", blankToNull(pick(raw, "价值流范围-起点")));
                w.attrs.put("scopeEnd", blankToNull(pick(raw, "价值流范围-结束")));
                w.attrs.put("activitiesText", blankToNull(pick(raw, "对应活动名单", "对应活动")));
                w.attrs.put("processKind", "VALUE_STREAM");
                w.attrs.put("level", "L2");
            }
            case "BUSINESS_EVENT" -> {
                w.attrs.put("domainName", blankToNull(pick(raw, "业务领域")));
                w.attrs.put("externalStakeholder", blankToNull(pick(raw, "外部干系人")));
                w.attrs.put("eventType", blankToNull(pick(raw, "事件类型")));
                w.attrs.put("trigger", blankToNull(pick(raw, "触发")));
                w.attrs.put("purpose", blankToNull(pick(raw, "事件目的")));
                w.attrs.put("definition", blankToNull(pick(raw, "事件定义")));
                w.attrs.put("scope", blankToNull(pick(raw, "事件范围")));
                w.attrs.put("dailyFrequency", blankToNull(pick(raw, "日发生频率")));
                w.attrs.put("annualGrowthRate", blankToNull(pick(raw, "年增长率")));
            }
            case "ACTIVITY" -> {
                w.level = "L3";
                w.attrs.put("domainName", blankToNull(pick(raw, "业务领域")));
                w.attrs.put("eventName", blankToNull(pick(raw, "业务事件")));
                w.attrs.put("verbClass", blankToNull(pick(raw, "动词类")));
                w.attrs.put("verb", blankToNull(pick(raw, "动词")));
                w.attrs.put("purpose", blankToNull(pick(raw, "活动目的")));
                w.attrs.put("definition", blankToNull(pick(raw, "活动定义")));
                w.attrs.put("scope", blankToNull(pick(raw, "活动范围-描述", "活动范围")));
                w.attrs.put("scopeStart", blankToNull(pick(raw, "活动范围-起点")));
                w.attrs.put("scopeEnd", blankToNull(pick(raw, "活动范围-结束")));
                w.attrs.put("scopeInclude", blankToNull(pick(raw, "活动范围-包括")));
                w.attrs.put("scopeExclude", blankToNull(pick(raw, "活动范围-不包括")));
                w.attrs.put("inputInfo", blankToNull(pick(raw, "输入业务信息", "输入信息")));
                w.attrs.put("inputEntities", blankToNull(pick(raw, "输入实体")));
                w.attrs.put("outputInfo", blankToNull(pick(raw, "输出业务信息", "输出信息")));
                w.attrs.put("outputEntities", blankToNull(pick(raw, "输出实体")));
                w.attrs.put("subdomain", blankToNull(pick(raw, "子领域")));
                w.attrs.put("customers", blankToNull(pick(raw, "客户")));
                w.attrs.put("products", blankToNull(pick(raw, "基础产品", "产品")));
                w.attrs.put("channels", blankToNull(pick(raw, "渠道")));
                w.attrs.put("partners", blankToNull(pick(raw, "合作方")));
                w.attrs.put("processKind", "ACTIVITY");
                w.attrs.put("level", "L3");
                w.attrs.put("orderNo", blankToNull(pick(raw, "序号")));
            }
            case "TASK" -> {
                String rawLevel = blankToNull(pick(raw, "流程级别", "级别"));
                if (rawLevel != null && rawLevel.equalsIgnoreCase("L3")) {
                    String l3Order = blankToNull(pick(raw, "序号", "编号"));
                    if (l3Order != null) ctx.taskL3Names.put(l3Order, name.strip());
                    jdbc.update("UPDATE eam_source_row SET category = 'REFERENCE', disposition = 'L3_REFERENCE' WHERE id = ?", rowId);
                    return;
                }
                w.attrs.put("rawOrderNo", blankToNull(pick(raw, "序号", "编号")));
                w.level = rawLevel == null ? "L4" : rawLevel.toUpperCase(Locale.ROOT);
                w.attrs.put("processKind", "TASK");
                w.attrs.put("level", w.level.toUpperCase(Locale.ROOT));
                w.attrs.put("flowName", blankToNull(pick(raw, "流程名称")));
                w.attrs.put("orderNo", blankToNull(pick(raw, "序号", "编号")));
                w.attrs.put("pds", blankToNull(pick(raw, "PDS", "目的")));
                w.attrs.put("definition", blankToNull(pick(raw, "PDS-定义", "定义")));
                w.attrs.put("scope", blankToNull(pick(raw, "范围-描述", "范围")));
                w.attrs.put("scopeInclude", blankToNull(pick(raw, "范围-包括")));
                w.attrs.put("scopeExclude", blankToNull(pick(raw, "范围-不包括")));
                w.attrs.put("inputInfo", blankToNull(pick(raw, "输入信息")));
                w.attrs.put("outputInfo", blankToNull(pick(raw, "输出信息")));
                w.attrs.put("inputEntities", blankToNull(pick(raw, "信息实体", "输入实体")));
                w.attrs.put("outputEntities", blankToNull(pick(raw, "输出实体")));
                w.attrs.put("entities", blankToNull(pick(raw, "实体（")));
                w.attrs.put("primaryEntity", blankToNull(pick(raw, "主要责任实体")));
                w.attrs.put("businessComponent", blankToNull(pick(raw, "业务组件")));
                w.attrs.put("customers", blankToNull(pick(raw, "客户")));
                w.attrs.put("products", blankToNull(pick(raw, "基础产品", "产品")));
                w.attrs.put("channels", blankToNull(pick(raw, "渠道")));
                w.attrs.put("partners", blankToNull(pick(raw, "合作方")));
                w.attrs.put("businessRole", blankToNull(pick(raw, "角色")));
                w.attrs.put("operationMode", blankToNull(pick(raw, "操作类型")));
            }
            case "BUSINESS_ROLE" -> {
                w.attrs.put("domainName", blankToNull(pick(raw, "业务领域")));
                w.attrs.put("purpose", blankToNull(pick(raw, "目的")));
                w.attrs.put("definition", blankToNull(pick(raw, "定义")));
                w.attrs.put("scope", blankToNull(pick(raw, "范围-描述", "范围")));
                w.attrs.put("scopeInclude", blankToNull(pick(raw, "范围-包括")));
                w.attrs.put("scopeExclude", blankToNull(pick(raw, "范围-不包括")));
            }
            case "BUSINESS_OBJECT" -> {
                w.attrs.put("purpose", blankToNull(pick(raw, "目的")));
                w.attrs.put("definition", blankToNull(pick(raw, "定义")));
                w.attrs.put("scope", blankToNull(pick(raw, "范围")));
                w.attrs.put("subject", blankToNull(pick(raw, "主题")));
                w.attrs.put("objectOwner", blankToNull(pick(raw, "业务对象负责人", "负责人")));
                w.attrs.put("architect", blankToNull(pick(raw, "专项架构师")));
                w.attrs.put("sourceAction", blankToNull(w.sourceAction));
            }
            case "ENTITY" -> {
                String objectName = blankToNull(pick(raw, "业务对象名称", "业务对象"));
                w.attrs.put("businessObject", objectName);
                w.attrs.put("isCore", "是".equals(strip(pick(raw, "是否核心实体", "核心实体"))));
                w.attrs.put("purpose", blankToNull(pick(raw, "目的")));
                w.attrs.put("definition", blankToNull(pick(raw, "定义")));
                w.attrs.put("scope", blankToNull(pick(raw, "范围")));
                w.attrs.put("implementationMode", blankToNull(pick(raw, "操作类型")));
                w.attrs.put("sourceAction", blankToNull(w.sourceAction));
            }
            case "PRODUCT" -> {
                String tier = pickProductTier(raw);
                w.attrs.put("productTier", tier);
                w.attrs.put("legacyProductText", blankToNull(pick(raw, "对应客户现状表三级产品", "现状产品")));
                w.attrs.put("purpose", blankToNull(pick(raw, "目的")));
                w.attrs.put("definition", blankToNull(pick(raw, "定义")));
                w.attrs.put("scope", blankToNull(pick(raw, "范围")));
                w.attrs.put("remarks", blankToNull(pick(raw, "备注")));
                String parentTier = switch (tier == null ? "" : tier) {
                    case "产品组" -> "产品线";
                    case "基础产品" -> "产品组";
                    default -> null;
                };
                if (parentTier != null) parentName = blankToNull(pick(raw, parentTier));
            }
            case "MARKET_CUSTOMER", "MARKET_CHANNEL", "MARKET_PARTNER" -> {
                String marketClass = template.endsWith("CUSTOMER") ? "客户" : template.endsWith("CHANNEL") ? "渠道" : "合作方";
                w.attrs.put("marketClass", marketClass);
                w.attrs.put("marketLevel", blankToNull(pick(raw, "所在层级", "层级")));
                w.attrs.put("purpose", blankToNull(pick(raw, "目的")));
                w.attrs.put("definition", blankToNull(pick(raw, "定义")));
                w.attrs.put("scope", blankToNull(pick(raw, "范围")));
                parentName = null;
                for (var e : raw.entrySet()) {
                    if (e.getKey().contains("上级")) {
                        parentName = e.getValue();
                        break;
                    }
                }
            }
            default -> {
            }
        }
        w.parentRef = parentName;
        if (w.parentRef != null) w.attrs.put("parentName", parentName);
        if (w.attrs.get("level") != null && w.type.equals("PROCESS")) {
            w.level = String.valueOf(w.attrs.get("level"));
        }
        String sourceKey = sourceCode != null && !sourceCode.isBlank()
                ? sourceCode.toUpperCase(Locale.ROOT)
                : (w.parentRef == null ? "" : w.parentRef + "|") + w.name;
        w.sourceKey = sourceKey;
        w.code = standardCode(sourceCode, w.prefix, w.scopeKey + "|" + w.type + "|" + (w.parentRef == null ? "" : w.parentRef) + "|" + w.name, ctx.codes);
        w.attrs.put("standardCode", w.code);
        w.attrs.put("sourceCode", sourceCode);
        ctx.itemsById.put(w.id, w);
        ctx.byType.computeIfAbsent(w.type, k -> new ArrayList<>()).add(w);
        ctx.byTypeName.computeIfAbsent(w.type + "|" + nameKey(w.name), k -> new ArrayList<>()).add(w);
        if (parentName != null && !parentName.isBlank()) {
            // parent resolution happens in pass two
        }
        if (w.sourceAction != null && w.sourceAction.contains("删除")) {
            w.action = "DELETE";
            w.state = "BLOCKED";
        }
    }

    private void supplement(Ctx ctx, String fileId, String sheetId, String kind, Map<String, String> raw, int rowNo) {
        if (raw.values().stream().allMatch(v -> v == null || v.isBlank())) return;
        if (raw.values().stream().anyMatch(v -> v.startsWith("释义"))) return;
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO eam_source_supplement (id, org_id, batch_id, file_id, sheet_id, kind, data_json, source_loc, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, ctx.orgId, ctx.batchId, fileId, sheetId, kind, data.encode(raw),
                "工作表行 " + rowNo, now());
        ctx.issueCounter.merge("supplement_" + kind, 1, Integer::sum);
    }

    private static boolean isInstructionRow(Map<String, String> raw) {
        for (var e : raw.entrySet()) {
            String value = e.getValue() == null ? "" : e.getValue().strip();
            if (value.isEmpty()) continue;
            if (value.startsWith("释义") || value.startsWith("填写L") || value.startsWith("按“") || value.startsWith("采用“")
                    || value.startsWith("当前已确认的业务领域名称") || value.startsWith("依据：")
                    || value.startsWith("业务领域编码M19沿用")
                    || value.contains("查找材料") || value.contains("名称不得重复") || value.contains("编码应唯一")
                    || value.contains("必填）") || value.startsWith("1.该字段必填")) {
                return true;
            }
        }
        return false;
    }

    private static boolean looksLikeInstruction(String value) {
        String v = value.strip();
        if (v.startsWith("填写") || v.startsWith("说明") || v.startsWith("该字段") || v.startsWith("示例")) return true;
        return v.matches("^\\d+[.、）)].*(必填|示例|说明|格式|选择).*");
    }

    private static String pickName(String template, Map<String, String> raw) {
        return switch (template) {
            case "CAPABILITY" -> pick(raw, "三级业务能力", "二级业务能力", "一级业务能力");
            case "HIGH_REQUIREMENT" -> pick(raw, "需求名称");
            case "DOMAIN" -> pick(raw, "业务领域名称", "名称");
            case "STAKEHOLDER" -> pick(raw, "干系人名称");
            case "VALUE_STREAM" -> {
                String exact = pickExact(raw, "价值流");
                yield exact != null ? exact : pick(raw, "名称");
            }
            case "BUSINESS_EVENT" -> pick(raw, "事件名称");
            case "ACTIVITY" -> pick(raw, "活动名称");
            case "TASK" -> pick(raw, "流程名称", "任务名称", "名称");
            case "BUSINESS_ROLE" -> pick(raw, "角色");
            case "BUSINESS_OBJECT" -> pick(raw, "名称", "业务对象名称");
            case "ENTITY" -> pick(raw, "实体名称");
            case "PRODUCT" -> pick(raw, "基础产品", "产品组", "产品线");
            case "MARKET_CUSTOMER" -> pickExact(raw, "客户细分");
            case "MARKET_CHANNEL" -> pickExact(raw, "渠道细分");
            case "MARKET_PARTNER" -> pickExact(raw, "合作方分类");
            default -> pick(raw, "名称");
        };
    }

    private static String pickCode(String template, Map<String, String> raw) {
        return switch (template) {
            case "HIGH_REQUIREMENT" -> pick(raw, "需求编号");
            case "DOMAIN" -> pick(raw, "业务领域编码", "领域编码");
            case "VALUE_STREAM" -> pick(raw, "价值流编码");
            case "ACTIVITY" -> pick(raw, "活动编码");
            case "TASK" -> null;
            case "BUSINESS_ROLE" -> null;
            case "REL_DEF" -> pick(raw, "关系ID");
            default -> pick(raw, "编码", "编号");
        };
    }

    private static String pick(Map<String, String> raw, String... fragments) {
        for (String fragment : fragments) {
            for (var entry : raw.entrySet()) {
                if (entry.getKey().contains(fragment) && entry.getValue() != null && !entry.getValue().isBlank()) {
                    return entry.getValue().strip();
                }
            }
        }
        return null;
    }

    private static String pickExact(Map<String, String> raw, String name) {
        for (var entry : raw.entrySet()) {
            if (entry.getKey().equals(name) && entry.getValue() != null && !entry.getValue().isBlank()) {
                return entry.getValue().strip();
            }
        }
        return null;
    }

    private static String pickProductTier(Map<String, String> raw) {
        for (String tier : List.of("基础产品", "产品组", "产品线")) {
            String value = pickExact(raw, tier);
            if (value != null && !value.isBlank()) return tier;
        }
        return "产品线";
    }

    private static String typeFor(String template) {
        return switch (template) {
            case "CAPABILITY" -> "CAPABILITY";
            case "HIGH_REQUIREMENT" -> "HIGH_REQUIREMENT";
            case "DOMAIN" -> "DOMAIN";
            case "STAKEHOLDER" -> "STAKEHOLDER";
            case "VALUE_STREAM", "ACTIVITY", "TASK" -> "PROCESS";
            case "BUSINESS_EVENT" -> "BUSINESS_EVENT";
            case "BUSINESS_ROLE" -> "BUSINESS_ROLE";
            case "BUSINESS_OBJECT" -> "BUSINESS_OBJECT";
            case "ENTITY" -> "ENTITY";
            case "PRODUCT" -> "PRODUCT";
            case "MARKET_CUSTOMER", "MARKET_CHANNEL", "MARKET_PARTNER" -> "MARKET";
            default -> "BUSINESS_COMPONENT";
        };
    }

    private static String prefixFor(String type, String template) {
        return switch (type) {
            case "CAPABILITY" -> "CAP";
            case "HIGH_REQUIREMENT" -> "HREQ";
            case "DOMAIN" -> "DOM";
            case "STAKEHOLDER" -> "STK";
            case "PROCESS" -> template.equals("TASK") ? "TSK" : template.equals("VALUE_STREAM") ? "VS" : "ACT";
            case "BUSINESS_EVENT" -> "EVT";
            case "BUSINESS_ROLE" -> "ROLE";
            case "BUSINESS_OBJECT" -> "BO";
            case "ENTITY" -> "ENT";
            case "PRODUCT" -> "PRD";
            case "MARKET" -> template.endsWith("CUSTOMER") ? "CUS" : template.endsWith("CHANNEL") ? "CHN" : "PTN";
            default -> "AST";
        };
    }

    private static String levelFor(String template, Map<String, String> raw) {
        return switch (template) {
            case "CAPABILITY" -> {
                if (pick(raw, "三级业务能力") != null) yield "3";
                if (pick(raw, "二级业务能力") != null) yield "2";
                yield "1";
            }
            case "VALUE_STREAM" -> "L2";
            case "ACTIVITY" -> "L3";
            case "TASK" -> {
                String lvl = pick(raw, "流程级别");
                yield lvl == null ? "L4" : lvl.toUpperCase(Locale.ROOT);
            }
            default -> null;
        };
    }

    private static String levelLetter(String level) {
        if (level == null) return "L1";
        return switch (level) {
            case "1" -> "L1";
            case "2" -> "L2";
            case "3" -> "L3";
            default -> level;
        };
    }

    private static String standardCode(String sourceCode, String prefix, String seed, Set<String> used) {
        String code = sanitizeCode(sourceCode);
        if (code == null || code.length() < 2) {
            code = prefix + "-" + sha256(seed.getBytes(StandardCharsets.UTF_8)).substring(0, 12).toUpperCase(Locale.ROOT);
        }
        if (!code.matches("^[A-Z0-9][A-Z0-9._-]{0,63}$")) {
            code = prefix + "-" + sha256(((sourceCode == null ? "" : sourceCode) + seed).getBytes(StandardCharsets.UTF_8)).substring(0, 12).toUpperCase(Locale.ROOT);
        }
        if (code.length() > 64) code = code.substring(0, 64);
        String base = code;
        int n = 1;
        while (!used.add(code)) {
            String suffix = "-" + (++n);
            code = base.length() + suffix.length() > 64 ? base.substring(0, 64 - suffix.length()) + suffix : base + suffix;
        }
        return code;
    }

    private static String sanitizeCode(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String v = raw.strip().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9._-]", "-").replaceAll("-+", "-");
        v = v.replaceAll("^[^A-Z0-9]+", "").replaceAll("-+$", "");
        if (v.length() > 64) v = v.substring(0, 64);
        return v.isBlank() ? null : v;
    }

    private static String nameKey(String name) {
        return name == null ? "" : name.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------- presentations

    private void parsePresentation(Ctx ctx, String fileId, byte[] bytes, String relativePath, String fileName, String topic) {
        int pages = 0;
        File temp = null;
        try {
            temp = writeTemp(bytes);
            try (var zipFile = new java.util.zip.ZipFile(temp)) {
            var slideNames = zipFile.stream().map(java.util.zip.ZipEntry::getName)
                    .filter(n -> n.matches("ppt/slides/slide\\d+\\.xml"))
                    .sorted(Comparator.comparingInt(n -> {
                        var m = java.util.regex.Pattern.compile("slide(\\d+)\\.xml").matcher(n);
                        return m.find() ? Integer.parseInt(m.group(1)) : 0;
                    })).toList();
            for (String slideName : slideNames) {
                pages++;
                String xml = new String(zipFile.getInputStream(zipFile.getEntry(slideName)).readAllBytes(), StandardCharsets.UTF_8);
                List<String> texts = extractTexts(xml);
                String all = String.join("\n", texts);
                String title = texts.isEmpty() ? "" : texts.get(0);
                String pageKind = fileName.contains("2.11") ? "ACTIVITY_TASK_CHART" : fileName.contains("2.6") ? "PROCESS_FRAMEWORK"
                        : fileName.contains("CPC") ? "CPC_VIEW" : "PRODUCT_VIEW";
                String slideId = UUID.randomUUID().toString();
                Map<String, Object> elements = new LinkedHashMap<>();
                elements.put("textCount", texts.size());
                elements.put("shapeCount", countMatches(xml, "<p:sp>"));
                elements.put("connectorCount", countMatches(xml, "<p:cxnSp>"));
                elements.put("texts", texts.size() > 400 ? texts.subList(0, 400) : texts);
                jdbc.update("""
                        INSERT INTO eam_source_slide (id, org_id, batch_id, file_id, page_no, title, page_kind, text_content,
                            elements_json, state, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'PARSED', ?)
                        """, slideId, ctx.orgId, ctx.batchId, fileId, pages, truncate(title, 390), pageKind, all,
                        data.encode(elements), now());
                ctx.slideCount++;
                Map<String, Object> slideInfo = new LinkedHashMap<>();
                slideInfo.put("id", slideId);
                slideInfo.put("fileId", fileId);
                slideInfo.put("pageNo", pages);
                slideInfo.put("title", title);
                slideInfo.put("pageKind", pageKind);
                slideInfo.put("text", all);
                slideInfo.put("sheetHint", fileName);
                slideInfo.put("fileName", fileName);
                ctx.slideTexts.add(slideInfo);
            }
            jdbc.update("UPDATE eam_source_file SET page_count = ?, state = 'PARSED' WHERE id = ?", pages, fileId);
            }
        } catch (Exception ex) {
            jdbc.update("UPDATE eam_source_file SET state = 'FAILED', error_message = ? WHERE id = ?",
                    "PPT 解析失败：" + ex.getMessage(), fileId);
            issue(ctx, "ERROR", "Q01_PPT_PARSE_FAILED", "PPT 解析失败：" + fileName + " · " + ex.getMessage(), fileId, null, null, null, null, null);
        } finally {
            if (temp != null) temp.delete();
        }
    }

    private File writeTemp(byte[] bytes) throws IOException {
        File temp = File.createTempFile("eam-ppt-", ".pptx");
        temp.deleteOnExit();
        try (OutputStream out = Files.newOutputStream(temp.toPath())) {
            out.write(bytes);
        }
        return temp;
    }

    private static int countMatches(String text, String token) {
        int count = 0, idx = 0;
        while ((idx = text.indexOf(token, idx)) >= 0) {
            count++;
            idx += token.length();
        }
        return count;
    }

    private static List<String> extractTexts(String xml) {
        var texts = new ArrayList<String>();
        try {
            var doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            var nodes = doc.getElementsByTagName("a:t");
            for (int i = 0; i < nodes.getLength(); i++) {
                String value = nodes.item(i).getTextContent();
                if (value != null && !value.isBlank()) texts.add(value.strip());
            }
        } catch (Exception ignored) {
        }
        return texts;
    }

    private void compareSlideCounts(Ctx ctx, String text, String fileName) {
        if (!fileName.contains("CPC") && !fileName.contains("市场")) return;
        var m2 = java.util.regex.Pattern.compile("(\\d+)\\s*个二级分类").matcher(text);
        var m3 = java.util.regex.Pattern.compile("(\\d+)\\s*个三级分类").matcher(text);
        Integer slideL2 = m2.find() ? Integer.parseInt(m2.group(1)) : null;
        Integer slideL3 = m3.find() ? Integer.parseInt(m3.group(1)) : null;
        if (slideL2 == null) return;
        String marketClass = fileName.contains("客户") || text.contains("客户分层") ? "客户" : fileName.contains("渠道") || text.contains("渠道分层") ? "渠道" : fileName.contains("合作方") || text.contains("合作方分层") ? "合作方" : null;
        if (marketClass == null) return;
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT r.cells_json FROM eam_source_row r JOIN eam_source_sheet s ON s.id = r.sheet_id
                WHERE r.org_id = ? AND r.batch_id = ? AND s.template_key = ?
                """, ctx.orgId, ctx.batchId, "MARKET_" + (marketClass.equals("客户") ? "CUSTOMER" : marketClass.equals("渠道") ? "CHANNEL" : "PARTNER"));
        int excelL2 = 0;
        for (var row : rows) {
            try {
                JsonNode cells = data.json.readTree(String.valueOf(row.get("cells_json")));
                String level = cells.path("所在层级").asText(cells.path("层级").asText(""));
                if ("2".equals(level.strip())) excelL2++;
            } catch (Exception ignored) {
            }
        }
        if (excelL2 > 0 && excelL2 != slideL2) {
            issue(ctx, "REVIEW", "Q09_SLIDE_COUNT_MISMATCH",
                    "《" + marketClass + "分类清单》二级分类 " + excelL2 + " 项与图示 " + slideL2 + " 项不一致，请确认采用口径",
                    null, null, null, null, null,
                    Map.of("marketClass", marketClass, "excel", excelL2, "slide", slideL2,
                            "slideL3", slideL3 == null ? 0 : slideL3, "file", fileName));
        }
    }

    // ---------------------------------------------------------------- finish parsing & relationships

    private void parseAll(Ctx ctx) {
        try {
            // Relation definitions & endpoints are parsed in a dedicated pass so row order in the sheet can be arbitrary.
            processRelations(ctx);
            processLegacyProducts(ctx);
            createTopics(ctx);
            resolveParentsAndLinks(ctx);
            analyzeExisting(ctx);
            createSlidesIssues(ctx);
            updateStatsAndState(ctx);
            jdbc.update("UPDATE eam_import_batch SET state = ?, phase = 'COMPLETE', updated_at = ? WHERE id = ?",
                    batchState(ctx), now(), ctx.batchId);
        } catch (RuntimeException ex) {
            jdbc.update("UPDATE eam_import_batch SET state = 'FAILED', phase = 'PARSE', error_message = ?, updated_at = ? WHERE id = ?",
                    truncate("解析异常：" + ex.getMessage(), 1900), now(), ctx.batchId);
            throw ex;
        }
    }

    private String batchState(Ctx ctx) {
        Integer errors = jdbc.queryForObject("SELECT COUNT(*) FROM eam_quality_issue WHERE org_id = ? AND batch_id = ? AND severity = 'ERROR' AND state = 'OPEN'",
                Integer.class, ctx.orgId, ctx.batchId);
        return errors != null && errors > 0 ? "NEEDS_ACTION" : "READY";
    }

    private void updateStatsAndState(Ctx ctx) {
        var stats = new LinkedHashMap<String, Object>();
        stats.put("itemsByType", grouped("SELECT asset_type, COUNT(*) FROM eam_batch_item WHERE org_id = ? AND batch_id = ? GROUP BY asset_type ORDER BY asset_type", ctx));
        stats.put("itemsByAction", grouped("SELECT action, COUNT(*) FROM eam_batch_item WHERE org_id = ? AND batch_id = ? GROUP BY action ORDER BY action", ctx));
        stats.put("itemsByState", grouped("SELECT state, COUNT(*) FROM eam_batch_item WHERE org_id = ? AND batch_id = ? GROUP BY state ORDER BY state", ctx));
        stats.put("issuesBySeverity", grouped("SELECT severity, COUNT(*) FROM eam_quality_issue WHERE org_id = ? AND batch_id = ? AND state = 'OPEN' GROUP BY severity ORDER BY severity", ctx));
        int items = count("SELECT COUNT(*) FROM eam_batch_item WHERE org_id = ? AND batch_id = ?", ctx);
        int links = count("SELECT COUNT(*) FROM eam_batch_link WHERE org_id = ? AND batch_id = ?", ctx);
        int issues = count("SELECT COUNT(*) FROM eam_quality_issue WHERE org_id = ? AND batch_id = ?", ctx);
        int errors = count("SELECT COUNT(*) FROM eam_quality_issue WHERE org_id = ? AND batch_id = ? AND severity = 'ERROR' AND state = 'OPEN'", ctx);
        stats.put("rows", ctx.rowCount);
        stats.put("supplements", jdbc.queryForObject("SELECT COUNT(*) FROM eam_source_supplement WHERE org_id = ? AND batch_id = ?", Integer.class, ctx.orgId, ctx.batchId));
        jdbc.update("""
                UPDATE eam_import_batch SET sheet_count = ?, slide_count = ?, item_count = ?, link_count = ?, issue_count = ?,
                    error_count = ?, stats_json = ?, file_count = ?, updated_at = ? WHERE id = ?
                """, ctx.sheetCount, ctx.slideCount, items, links, issues, errors, data.encode(stats), ctx.fileCount, now(), ctx.batchId);
    }

    private Map<String, Long> grouped(String sql, Ctx ctx) {
        var map = new LinkedHashMap<String, Long>();
        jdbc.query(sql, rs -> { map.put(rs.getString(1), rs.getLong(2)); }, ctx.orgId, ctx.batchId);
        return map;
    }

    private int count(String sql, Ctx ctx) {
        Integer value = jdbc.queryForObject(sql, Integer.class, ctx.orgId, ctx.batchId);
        return value == null ? 0 : value;
    }

    private void createTopics(Ctx ctx) {
        Map<String, Work> topics = new LinkedHashMap<>();
        for (Work w : new ArrayList<>(ctx.itemsById.values())) {
            if (w.topic == null || w.topic.isBlank()) continue;
            Work topic = topics.get(w.topic);
            if (topic == null) {
                topic = new Work();
                topic.id = UUID.randomUUID().toString();
                topic.assetId = UUID.randomUUID().toString();
                topic.type = "TOPIC";
                topic.prefix = "TOP";
                topic.name = w.topic;
                topic.topic = w.topic;
                topic.scopeKey = w.topic;
                topic.level = null;
                topic.code = standardCode(null, "TOP", "topic|" + w.topic, ctx.codes);
                topic.attrs.put("topic", w.topic);
                topic.attrs.put("standardCode", topic.code);
                topic.sourceKey = "topic|" + w.topic;
                ctx.itemsById.put(topic.id, topic);
                ctx.byType.computeIfAbsent("TOPIC", k -> new ArrayList<>()).add(topic);
                topics.put(w.topic, topic);
            }
            LinkWork link = new LinkWork();
            link.id = UUID.randomUUID().toString();
            link.sourceItemId = w.id;
            link.targetItemId = topic.id;
            link.targetRef = w.topic;
            link.relationKey = "in_topic";
            link.relationType = "IN_TOPIC";
            link.sourceLoc = "工作表 " + w.rowNo;
            ctx.links.add(link);
        }
    }

    private void processRelations(Ctx ctx) {
        List<String> sheetIds = jdbc.queryForList("""
                SELECT id FROM eam_source_sheet WHERE org_id = ? AND batch_id = ? AND template_key IN ('REL_DEF','REL_EDGE')
                """, String.class, ctx.orgId, ctx.batchId);
        if (sheetIds.isEmpty()) return;
        Map<String, RelDef> defs = new LinkedHashMap<>();
        List<Map<String, Object>> edgeRows = new ArrayList<>();
        for (String sheetId : sheetIds) {
            String template = jdbc.queryForObject("SELECT template_key FROM eam_source_sheet WHERE id = ?", String.class, sheetId);
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, row_no, cells_json FROM eam_source_row WHERE sheet_id = ? ORDER BY row_no", sheetId);
            for (var row : rows) {
                try {
                    JsonNode cells = data.json.readTree(String.valueOf(row.get("cells_json")));
                    Map<String, String> raw = new LinkedHashMap<>();
                    cells.fields().forEachRemaining(e -> raw.put(e.getKey(), e.getValue().asText()));
                    if (template.equals("REL_DEF")) {
                        String rid = pick(raw, "关系ID");
                        if (rid == null || rid.isBlank() || rid.equalsIgnoreCase("关系ID") || looksLikeInstruction(rid)) continue;
                        RelDef def = new RelDef();
                        def.id = rid.strip().toUpperCase(Locale.ROOT);
                        def.name = pick(raw, "关系名称");
                        def.type = pick(raw, "关系类型");
                        def.rawType = def.type;
                        def.description = pick(raw, "关系描述");
                        def.constraint = pick(raw, "约束条件");
                        def.rule = pick(raw, "业务规则");
                        defs.put(def.id, def);
                        String supId = UUID.randomUUID().toString();
                        jdbc.update("""
                                INSERT INTO eam_source_supplement (id, org_id, batch_id, file_id, sheet_id, kind, data_json, source_loc, created_at)
                                VALUES (?, ?, ?, ?, ?, 'RELATION_DEFINITION', ?, ?, ?)
                                """, supId, ctx.orgId, ctx.batchId,
                                jdbc.queryForObject("SELECT file_id FROM eam_source_sheet WHERE id = ?", String.class, sheetId),
                                sheetId, data.encode(Map.of("relationId", def.id, "name", orEmpty(def.name), "type", orEmpty(def.type),
                                        "description", orEmpty(def.description), "constraint", orEmpty(def.constraint), "rule", orEmpty(def.rule))),
                                "实体关系定义清单 行 " + row.get("row_no"), now());
                    } else {
                        Map<String, Object> item = new LinkedHashMap<>(row);
                        item.put("raw", raw);
                        edgeRows.add(item);
                    }
                } catch (Exception ignored) {
                }
            }
        }
        for (var edge : edgeRows) {
            @SuppressWarnings("unchecked")
            Map<String, String> raw = (Map<String, String>) edge.get("raw");
            String fromRaw = null, toRaw = null;
            for (var e : raw.entrySet()) {
                if (e.getKey().toLowerCase(Locale.ROOT).startsWith("from")) fromRaw = e.getValue();
                if (e.getKey().toLowerCase(Locale.ROOT).startsWith("to")) toRaw = e.getValue();
            }
            String rid = pick(raw, "关系ID");
            if (fromRaw == null || toRaw == null || rid == null || rid.isBlank()) {
                issue(ctx, "ERROR", "Q04_RELATION_ROW_INVALID", "实体关系清单存在缺少 from/to/关系ID 的记录", null, null,
                        ((Number) edge.get("row_no")).intValue(), null, null, Map.of("raw", raw));
                continue;
            }
            RelDef def = defs.get(rid.strip().toUpperCase(Locale.ROOT));
            if (def == null) {
                issue(ctx, "ERROR", "Q04_RELATION_DEF_MISSING", "关系 " + rid + " 在关系定义清单中不存在", null, null,
                        ((Number) edge.get("row_no")).intValue(), null, null, Map.of("relationId", rid));
                continue;
            }
            Endpoint from = resolveEndpoint(ctx, fromRaw);
            Endpoint to = resolveEndpoint(ctx, toRaw);
            if (from.work == null && from.existing == null) {
                issue(ctx, "REVIEW", "Q04_RELATION_ENDPOINT_UNRESOLVED", "关系 " + rid + " 来源端未找到：" + fromRaw,
                        null, null, ((Number) edge.get("row_no")).intValue(), null, null, Map.of("side", "from", "value", fromRaw));
                continue;
            }
            if (to.work == null && to.existing == null) {
                issue(ctx, "REVIEW", "Q04_RELATION_ENDPOINT_UNRESOLVED", "关系 " + rid + " 目标端未找到：" + toRaw,
                        null, null, ((Number) edge.get("row_no")).intValue(), null, null, Map.of("side", "to", "value", toRaw));
                continue;
            }
            if (from.work == null) {
                issue(ctx, "REVIEW", "Q04_RELATION_SOURCE_NOT_IN_BATCH", "关系 " + rid + " 来源端不在当前导入批次，无法自动建边",
                        null, null, ((Number) edge.get("row_no")).intValue(), null, null, Map.of("from", fromRaw));
                continue;
            }
            LinkWork lw = new LinkWork();
            lw.id = UUID.randomUUID().toString();
            lw.sourceItemId = from.work.id;
            lw.targetItemId = to.work == null ? null : to.work.id;
            lw.targetId = to.existing == null ? null : to.existing.id();
            lw.targetRef = toRaw;
            lw.relationKey = def.id.toLowerCase(Locale.ROOT);
            lw.relationType = relationTypeFor(def.type);
            lw.sourceRelationId = def.id;
            lw.relationName = def.name;
            lw.rawType = def.type;
            lw.metadataJson = data.encode(Map.of("description", orEmpty(def.description),
                    "constraint", orEmpty(def.constraint), "businessRule", orEmpty(def.rule),
                    "rawType", orEmpty(def.type), "relationId", def.id));
            lw.sourceLoc = "实体关系清单 行 " + edge.get("row_no");
            ctx.links.add(lw);
        }
    }

    private record Endpoint(Work work, Asset existing) {}

    private Endpoint resolveEndpoint(Ctx ctx, String raw) {
        if (raw == null) return new Endpoint(null, null);
        String value = raw.strip();
        String objectFilter = null;
        var m = java.util.regex.Pattern.compile("[（(]\\s*业务对象\\s*[:：]\\s*([^）)]+)[）)]").matcher(value);
        if (m.find()) {
            objectFilter = m.group(1).strip();
            value = value.substring(0, m.start()).strip();
        }
        List<Work> candidates = new ArrayList<>();
        for (Work w : ctx.byTypeName.getOrDefault("ENTITY|" + nameKey(value), List.of())) {
            if (objectFilter == null || objectFilter.equals(w.attrs.get("businessObject"))
                    || nameKey(objectFilter).equals(nameKey(String.valueOf(w.attrs.get("businessObject"))))) {
                candidates.add(w);
            }
        }
        if (candidates.size() == 1) return new Endpoint(candidates.get(0), null);
        if (candidates.isEmpty() && objectFilter != null) {
            for (Work w : ctx.byTypeName.getOrDefault("BUSINESS_OBJECT|" + nameKey(value), List.of())) {
                return new Endpoint(w, null);
            }
        }
        if (candidates.size() > 1) return new Endpoint(null, null);
        return new Endpoint(null, null);
    }

    private static String relationTypeFor(String rawType) {
        String type = rawType == null ? "" : rawType;
        if (type.contains("从属")) return "DEPENDS_ON";
        if (type.contains("关联")) return "RELATES_TO";
        return "RELATES_TO";
    }

    private void processLegacyProducts(Ctx ctx) {
        var products = ctx.byType.getOrDefault("PRODUCT", List.of());
        Map<String, Work> legacyByKey = new LinkedHashMap<>();
        for (Work product : products) {
            Object legacyObj = product.attrs.get("legacyProductText");
            if (legacyObj == null || String.valueOf(legacyObj).isBlank()) continue;
            String text = String.valueOf(legacyObj).strip();
            if ("/".equals(text) || "—".equals(text) || "-".equals(text)) continue;
            for (String part : text.split("[、,，;；\\n]+")) {
                String legacyName = part.strip();
                if (legacyName.isEmpty() || legacyName.length() > 200) continue;
                String key = nameKey(legacyName);
                Work legacy = legacyByKey.get(key);
                if (legacy == null) {
                    legacy = new Work();
                    legacy.id = UUID.randomUUID().toString();
                    legacy.assetId = UUID.randomUUID().toString();
                    legacy.type = "LEGACY_PRODUCT";
                    legacy.prefix = "LPRD";
                    legacy.name = legacyName;
                    legacy.topic = product.topic;
                    legacy.scopeKey = product.scopeKey;
                    legacy.code = standardCode(null, "LPRD", "legacy|" + key, ctx.codes);
                    legacy.attrs.put("standardCode", legacy.code);
                    legacy.sourceKey = "legacy|" + key;
                    legacy.parentRef = product.name;
                    ctx.itemsById.put(legacy.id, legacy);
                    ctx.byType.computeIfAbsent("LEGACY_PRODUCT", k -> new ArrayList<>()).add(legacy);
                    legacyByKey.put(key, legacy);
                }
                LinkWork lw = new LinkWork();
                lw.id = UUID.randomUUID().toString();
                lw.sourceItemId = product.id;
                lw.targetItemId = legacy.id;
                lw.targetRef = legacyName;
                lw.relationKey = "corresponds_to";
                lw.relationType = "CORRESPONDS_TO";
                lw.sourceLoc = "工作表 " + product.rowNo;
                ctx.links.add(lw);
            }
        }
    }

    private void resolveParentsAndLinks(Ctx ctx) {
        for (Work w : new ArrayList<>(ctx.itemsById.values())) {
            if (w.parentRef != null && !w.parentRef.isBlank() && !w.parentRef.equals(w.name)) {
                String parentType = parentTypeFor(w);
                Work parent = findOne(ctx, parentType, w.parentRef);
                if (parent != null && parent != w) {
                    LinkWork lw = link(w, parent, null, w.parentRef, parent.type.equals("DOMAIN") && w.type.equals("PROCESS") && "VALUE_STREAM".equals(w.attrs.get("processKind"))
                            ? "in_domain" : "parent", "PART_OF");
                    lw.sourceLoc = "工作表 " + w.rowNo + " 上级引用";
                    ctx.links.add(lw);
                    w.attrs.put("parentName", parent.name);
                    w.parentRef = parent.id;
                } else if (!"VALUE_STREAM".equals(w.attrs.get("processKind")) || !w.attrs.containsKey("domainName")) {
                    issue(ctx, "REVIEW", "Q03_PARENT_UNRESOLVED", "【" + w.type + "】" + w.name + " 未解析到上级：" + w.parentRef,
                            w.fileId, w.sheetId, w.rowNo, w.id, null, Map.of("parentRef", w.parentRef, "expectedType", parentType));
                }
            }
            switch (w.type) {
                case "HIGH_REQUIREMENT" -> {
                    linkByName(ctx, w, w.attrs.get("relatedCapabilities"), "CAPABILITY", "requires", "REQUIRES", "关联能力");
                    linkByName(ctx, w, w.attrs.get("domainName"), "DOMAIN", "in_domain", "PART_OF", "业务领域");
                }
                case "CAPABILITY" -> {
                    linkByName(ctx, w, w.attrs.get("domainName"), "DOMAIN", "in_domain", "PART_OF", "所属领域");
                    linkByName(ctx, w, w.attrs.get("responsibleActivityText"), "PROCESS", "realized_by", "SUPPORTS", "责任活动", true);
                }
                case "DOMAIN" -> {
                    linkByName(ctx, w, w.attrs.get("executiveRole"), "BUSINESS_ROLE", "performed_by", "SUPPORTS", "执行角色");
                }
                case "STAKEHOLDER" -> linkByName(ctx, w, w.attrs.get("domainName"), "DOMAIN", "in_domain", "PART_OF", "业务领域");
                case "VALUE_STREAM" -> {
                    linkByName(ctx, w, w.attrs.get("domainName"), "DOMAIN", "in_domain", "PART_OF", "业务领域");
                    linkByName(ctx, w, w.attrs.get("activitiesText"), "PROCESS", "contains", "PART_OF", "对应活动", true);
                }
                case "BUSINESS_EVENT" -> {
                    linkByName(ctx, w, w.attrs.get("domainName"), "DOMAIN", "in_domain", "PART_OF", "业务领域");
                    linkByName(ctx, w, w.attrs.get("externalStakeholder"), "STAKEHOLDER", "triggers", "TRIGGERS", "外部干系人");
                }
                case "PROCESS" -> {
                    String kind = String.valueOf(w.attrs.getOrDefault("processKind", ""));
                    if ("ACTIVITY".equals(kind)) {
                        String code = String.valueOf(w.attrs.getOrDefault("sourceCode", ""));
                        if (code != null && code.lastIndexOf('-') > 0) {
                            String guessed = code.substring(0, code.lastIndexOf('-'));
                            Work vs = findOne(ctx, "PROCESS", guessed, "VALUE_STREAM");
                            if (vs != null && vs != w) {
                                LinkWork lw = link(w, vs, null, guessed, "parent", "PART_OF");
                                lw.sourceLoc = "活动编码 " + code;
                                ctx.links.add(lw);
                            }
                        }
                        linkByName(ctx, w, w.attrs.get("domainName"), "DOMAIN", "in_domain", "PART_OF", "业务领域");
                        linkByName(ctx, w, w.attrs.get("eventName"), "BUSINESS_EVENT", "starts", "TRIGGERS", "触发事件");
                        linkByName(ctx, w, w.attrs.get("inputEntities"), "ENTITY", "input_entity", "READS", "输入实体");
                        linkByName(ctx, w, w.attrs.get("outputEntities"), "ENTITY", "output_entity", "WRITES", "输出实体");
                        linkByName(ctx, w, w.attrs.get("subdomain"), "DOMAIN", "subdomain", "PART_OF", "子领域");
                        linkByName(ctx, w, w.attrs.get("customers"), "MARKET", "serves_customer", "SUPPORTS", "客户");
                        linkByName(ctx, w, w.attrs.get("products"), "PRODUCT", "uses_product", "SUPPORTS", "产品");
                        linkByName(ctx, w, w.attrs.get("channels"), "MARKET", "via_channel", "SUPPORTS", "渠道");
                        linkByName(ctx, w, w.attrs.get("partners"), "MARKET", "with_partner", "SUPPORTS", "合作方");
                    } else if ("TASK".equals(kind)) {
                        String flowName = String.valueOf(w.attrs.getOrDefault("flowName", ""));
                        Work activity = null;
                        if (flowName != null && !flowName.isBlank() && !flowName.equals(w.name)) {
                            activity = findOne(ctx, "PROCESS", flowName, "ACTIVITY");
                        }
                        if (activity == null) {
                            String orderNo = String.valueOf(w.attrs.getOrDefault("orderNo", ""));
                            if (orderNo != null && orderNo.lastIndexOf('-') > 0) {
                                String parentNo = orderNo.substring(0, orderNo.lastIndexOf('-'));
                                String l3Name = ctx.taskL3Names.get(parentNo);
                                if (l3Name != null) activity = findOne(ctx, "PROCESS", l3Name, "ACTIVITY");
                                if (activity == null) {
                                    for (Work candidate : ctx.byType.getOrDefault("PROCESS", List.of())) {
                                        if ("ACTIVITY".equals(candidate.attrs.get("processKind"))
                                                && Objects.equals(parentNo, String.valueOf(candidate.attrs.getOrDefault("orderNo", "")))) {
                                            if (activity == null) activity = candidate;
                                            else if (activity != candidate) activity = null;
                                        }
                                    }
                                }
                            }
                        }
                        if (activity != null) {
                            LinkWork lw = link(w, activity, null, activity.name, "parent", "PART_OF");
                            lw.sourceLoc = "任务顺序号/流程名称引用";
                            ctx.links.add(lw);
                        }
                        linkByName(ctx, w, w.attrs.get("businessRole"), "BUSINESS_ROLE", "performed_by", "SUPPORTS", "执行角色");
                        linkByName(ctx, w, w.attrs.get("inputEntities"), "ENTITY", "input_entity", "READS", "输入实体");
                        linkByName(ctx, w, w.attrs.get("outputEntities"), "ENTITY", "output_entity", "WRITES", "输出实体");
                        linkByName(ctx, w, w.attrs.get("primaryEntity"), "ENTITY", "primary_entity", "OPERATES", "主要责任实体");
                        linkByName(ctx, w, w.attrs.get("customers"), "MARKET", "serves_customer", "SUPPORTS", "客户");
                        linkByName(ctx, w, w.attrs.get("products"), "PRODUCT", "uses_product", "SUPPORTS", "产品");
                        linkByName(ctx, w, w.attrs.get("channels"), "MARKET", "via_channel", "SUPPORTS", "渠道");
                        linkByName(ctx, w, w.attrs.get("partners"), "MARKET", "with_partner", "SUPPORTS", "合作方");
                    }
                }
                case "ENTITY" -> {
                    linkByName(ctx, w, w.attrs.get("businessObject"), "BUSINESS_OBJECT", "belongs_to_object", "BELONGS_TO_OBJECT", "业务对象");
                }
                case "BUSINESS_ROLE" -> linkByName(ctx, w, w.attrs.get("domainName"), "DOMAIN", "in_domain", "PART_OF", "业务领域");
                default -> {
                }
            }
        }
        // Deletion markers become blocking issues after entity links are known.
        for (Work w : ctx.itemsById.values()) {
            if ("DELETE".equals(w.action)) {
                List<LinkWork> related = new ArrayList<>();
                for (LinkWork lw : ctx.links) {
                    if (Objects.equals(lw.sourceItemId, w.id) || Objects.equals(lw.targetItemId, w.id)) related.add(lw);
                }
                String ridList = related.stream().map(l -> l.sourceRelationId == null ? l.relationType : l.sourceRelationId)
                        .distinct().reduce((a, b) -> a + "," + b).orElse("");
                boolean core = Boolean.TRUE.equals(w.attrs.get("isCore"));
                String msg = (core ? "核心实体" : "实体") + "“" + w.name + "”标注删除，涉及 " + related.size()
                        + " 条关系" + (ridList.isBlank() ? "" : "（" + ridList + "）");
                issue(ctx, "ERROR", "Q06_REFERENCED_DELETION", msg, w.fileId, w.sheetId, w.rowNo, w.id, null,
                        Map.of("links", related.size(), "relationIds", ridList, "isCore", core));
            }
            if ("BUSINESS_OBJECT".equals(w.type) && (w.sourceAction == null || w.sourceAction.isBlank())) {
                issue(ctx, "REVIEW", "Q07_MISSING_ACTION", "业务对象“" + w.name + "”未填写操作标记", w.fileId, w.sheetId, w.rowNo, w.id, null, Map.of());
            }
            if ("ENTITY".equals(w.type) && (w.sourceAction == null || w.sourceAction.isBlank())) {
                issue(ctx, "REVIEW", "Q07_MISSING_ACTION", "实体“" + w.name + "”未填写操作标记", w.fileId, w.sheetId, w.rowNo, w.id, null, Map.of());
            }
        }
        // Core entity check per object that has mapped entities.
        Map<String, List<Work>> entitiesByObject = new HashMap<>();
        for (Work entity : ctx.byType.getOrDefault("ENTITY", List.of())) {
            Object obj = entity.attrs.get("businessObject");
            if (obj != null) entitiesByObject.computeIfAbsent(nameKey(String.valueOf(obj)), k -> new ArrayList<>()).add(entity);
        }
        for (Work object : ctx.byType.getOrDefault("BUSINESS_OBJECT", List.of())) {
            List<Work> entities = entitiesByObject.getOrDefault(nameKey(object.name), List.of());
            if (!entities.isEmpty() && entities.stream().noneMatch(e -> Boolean.TRUE.equals(e.attrs.get("isCore")))) {
                issue(ctx, "REVIEW", "Q05_NO_CORE_ENTITY", "业务对象“" + object.name + "”映射的 " + entities.size() + " 个实体中没有核心实体",
                        object.fileId, object.sheetId, object.rowNo, object.id, null, Map.of("entities", entities.size()));
            }
        }
    }

    private static String parentTypeFor(Work w) {
        return switch (w.type) {
            case "PROCESS" -> "PROCESS";
            case "LEGACY_PRODUCT" -> "PRODUCT";
            default -> w.type;
        };
    }

    private LinkWork link(Work source, Work target, Asset existing, String targetRef, String key, String type) {
        LinkWork lw = new LinkWork();
        lw.id = UUID.randomUUID().toString();
        lw.sourceItemId = source.id;
        lw.targetItemId = target == null ? null : target.id;
        lw.targetId = existing == null ? null : existing.id();
        lw.targetRef = targetRef;
        lw.relationKey = key;
        lw.relationType = type;
        lw.sourceLoc = "行 " + source.rowNo;
        return lw;
    }

    private Work findOne(Ctx ctx, String type, String nameOrCode) {
        return findOne(ctx, type, nameOrCode, null);
    }

    private Work findOne(Ctx ctx, String type, String nameOrCode, String processKind) {
        if (nameOrCode == null || nameOrCode.isBlank()) return null;
        String value = nameOrCode.strip();
        if (value.equals("/") || value.equals("—") || value.equals("-")) return null;
        List<Work> candidates = new ArrayList<>();
        for (Work w : ctx.byType.getOrDefault(type, List.of())) {
            if (processKind != null) {
                String kind = String.valueOf(w.attrs.getOrDefault("processKind", ""));
                if (!processKind.equals(kind)) continue;
            }
            if (w.name.equals(value) || nameKey(w.name).equals(nameKey(value)) || w.code.equalsIgnoreCase(value)
                    || (w.attrs.get("sourceCode") != null && String.valueOf(w.attrs.get("sourceCode")).equalsIgnoreCase(value))) {
                candidates.add(w);
            }
        }
        if (candidates.size() == 1) return candidates.get(0);
        if (candidates.isEmpty() && processKind == null) {
            if (type.equals("MARKET")) {
                for (Work w : ctx.byType.getOrDefault("MARKET", List.of())) {
                    if (w.name.equals(value) || nameKey(w.name).equals(nameKey(value))) candidates.add(w);
                }
            }
        }
        return candidates.size() == 1 ? candidates.get(0) : null;
    }

    private void linkByName(Ctx ctx, Work source, Object rawValue, String targetType, String key, String type, String fieldLabel) {
        linkByName(ctx, source, rawValue, targetType, key, type, fieldLabel, false);
    }

    private void linkByName(Ctx ctx, Work source, Object rawValue, String targetType, String key, String type, String fieldLabel, boolean multi) {
        if (rawValue == null) return;
        String text = String.valueOf(rawValue).strip();
        if (text.isBlank() || text.equals("/") || text.equals("—") || text.equals("-") || text.equals("无") || text.equals("不适用")) return;
        List<String> parts = new ArrayList<>();
        if (multi) {
            for (String p : text.split("[、;；\\n]+")) {
                String part = p.strip();
                if (!part.isEmpty()) parts.add(part);
            }
        }
        if (parts.isEmpty()) parts.add(text);
        for (String ref : parts) {
            Work target = findOne(ctx, targetType, ref);
            if (target != null && target != source) {
                boolean duplicate = ctx.links.stream().anyMatch(l -> l.sourceItemId.equals(source.id)
                        && l.targetItemId != null && l.targetItemId.equals(target.id) && l.relationKey.equals(key));
                if (!duplicate) ctx.links.add(link(source, target, null, ref, key, type));
                continue;
            }
            List<Asset> existing = ctx.existingByName.getOrDefault(targetType + "|" + nameKey(ref), List.of());
            if (existing.size() == 1) {
                LinkWork lw = link(source, null, existing.get(0), ref, key, type);
                ctx.links.add(lw);
                continue;
            }
            if (existing.size() > 1) {
                issue(ctx, "REVIEW", "Q04_AMBIGUOUS_TARGET", "【" + source.type + "】" + source.name + " 的" + fieldLabel + "“" + ref + "”存在多个同名资产，未自动建边",
                        source.fileId, source.sheetId, source.rowNo, source.id, null, Map.of("field", fieldLabel, "value", ref, "targetType", targetType));
            } else {
                issue(ctx, "REVIEW", "Q04_REFERENCE_UNRESOLVED", "【" + source.type + "】" + source.name + " 的" + fieldLabel + "“" + ref + "”未匹配到" + targetType,
                        source.fileId, source.sheetId, source.rowNo, source.id, null, Map.of("field", fieldLabel, "value", ref, "targetType", targetType));
            }
        }
    }

    private void analyzeExisting(Ctx ctx) {
        String baseline = data.baseline(ctx.orgId, false);
        for (Work w : new ArrayList<>(ctx.itemsById.values())) {
            Asset existing = ctx.existingByCode.get("BUSINESS|" + w.type + "|" + w.code);
            if (existing == null) {
                Asset sameCodeOtherType = null;
                for (var e : ctx.existingByCode.entrySet()) {
                    if (e.getKey().startsWith("BUSINESS|") && e.getKey().endsWith("|" + w.code) && !e.getValue().type().equals(w.type)) {
                        sameCodeOtherType = e.getValue();
                    }
                }
                if (sameCodeOtherType != null) {
                    w.action = "NEW";
                    w.state = "BLOCKED";
                    issue(ctx, "ERROR", "Q02_CODE_CONFLICT", "编码 " + w.code + " 已被其他类型资产 " + sameCodeOtherType.type() + " 占用",
                            w.fileId, w.sheetId, w.rowNo, w.id, null, Map.of("existingId", sameCodeOtherType.id()));
                } else if (!"DELETE".equals(w.action)) {
                    w.action = "NEW";
                    w.state = "READY";
                }
                continue;
            }
            if (!existing.type().equals(w.type)) {
                w.action = "UPDATE";
                w.state = "BLOCKED";
                issue(ctx, "ERROR", "Q02_TYPE_CONFLICT", "编码 " + w.code + " 已存在且类型不同：" + existing.type(),
                        w.fileId, w.sheetId, w.rowNo, w.id, null, Map.of("existingId", existing.id()));
                continue;
            }
            w.before = data.json.convertValue(existing.attributes(), new TypeReference<Map<String, Object>>() {});
            w.baseVersion = existing.version();
            w.assetId = existing.id();
            Map<String, Object> current = new LinkedHashMap<>(w.before == null ? Map.of() : w.before);
            current.remove("raw");
            current.remove("sourceCode");
            current.remove("standardCode");
            Map<String, Object> incoming = new LinkedHashMap<>(w.attrs);
            incoming.remove("raw");
            incoming.remove("sourceCode");
            incoming.remove("standardCode");
            boolean same = canonical(current).equals(canonical(incoming));
            if ("DELETE".equals(w.action)) {
                if (same) {
                    w.action = "UNCHANGED";
                    w.state = "UNCHANGED";
                    jdbc.update("UPDATE eam_quality_issue SET state = 'RESOLVED', resolution_json = ?, resolved_at = ? WHERE org_id = ? AND batch_id = ? AND item_id = ? AND state = 'OPEN'",
                            data.encode(Map.of("action", "PREVIOUSLY_RESOLVED", "reason", "与已发布版本一致，沿用上次人工裁决")), now(), ctx.orgId, ctx.batchId, w.id);
                } else {
                    w.state = "BLOCKED";
                }
            } else {
                w.action = "UPDATE";
                w.state = same ? "UNCHANGED" : "READY";
            }
            w.attrs.put("updatedFromVersion", existing.version());
        }
        // For unchanged items, compare links too.
        for (Work w : ctx.itemsById.values()) {
            if (!"UNCHANGED".equals(w.state)) continue;
            List<LinkWork> outgoing = ctx.links.stream().filter(l -> l.sourceItemId.equals(w.id)).toList();
            List<Relation> base = data.version(ctx.orgId, w.assetId, w.baseVersion == null ? 1 : w.baseVersion).relations();
            boolean sameLinks = outgoing.size() == base.size();
            if (sameLinks) {
                for (LinkWork lw : outgoing) {
                    String targetId = lw.targetItemId != null
                            ? (ctx.itemsById.get(lw.targetItemId) == null ? null : ctx.itemsById.get(lw.targetItemId).assetId)
                            : lw.targetId;
                    if (targetId == null || base.stream().noneMatch(r -> r.targetId().equals(targetId)
                            && (r.relationKey() == null ? r.type().toLowerCase(Locale.ROOT) : r.relationKey()).equals(lw.relationKey))) {
                        sameLinks = false;
                        break;
                    }
                }
            }
            if (!sameLinks) {
                w.state = "READY";
                w.action = "UPDATE";
            }
        }
        // record all works and links
        OffsetDateTime ts = now();
        for (Work w : ctx.itemsById.values()) {
            int openIssues = (int) ctx.issues.stream().filter(o -> w.id.equals(o[5])).count();
            jdbc.update("""
                    INSERT INTO eam_batch_item (id, org_id, batch_id, asset_id, domain, asset_type, level, code, name,
                        scope_key, source_key, action, state, base_version, attributes_json, before_json, source_row_id,
                        source_file_id, sheet_id, row_no, parent_ref, issue_count, created_at, updated_at)
                    VALUES (?, ?, ?, ?, 'BUSINESS', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, w.id, ctx.orgId, ctx.batchId, w.assetId, w.type, w.level, w.code, truncate(w.name, 390),
                    w.scopeKey == null ? "" : truncate(w.scopeKey, 190), w.sourceKey, w.action, w.state, w.baseVersion,
                    data.encode(w.attrs), w.before == null ? null : data.encode(w.before), w.sourceRowId, w.fileId,
                    w.sheetId, w.rowNo, w.parentRef == null || w.parentRef.length() != 36 ? w.parentRef : w.parentRef,
                    openIssues, ts, ts);
            if (w.sourceRowId != null) {
                jdbc.update("UPDATE eam_source_row SET item_id = ?, disposition = ? WHERE id = ?", w.id,
                        "SKIPPED".equals(w.state) ? "SKIPPED" : "IMPORTED", w.sourceRowId);
            }
        }
        for (LinkWork lw : ctx.links) {
            jdbc.update("""
                    INSERT INTO eam_batch_link (id, org_id, batch_id, source_item_id, target_ref, target_item_id,
                        target_id, relation_key, relation_type, source_relation_id, relation_name, raw_type, metadata_json,
                        source_loc, state, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, lw.id, ctx.orgId, ctx.batchId, lw.sourceItemId, truncate(lw.targetRef, 390), lw.targetItemId,
                    lw.targetId, lw.relationKey, lw.relationType, lw.sourceRelationId, lw.relationName, lw.rawType,
                    lw.metadataJson, lw.sourceLoc, resolveLinkState(ctx, lw), ts);
        }
        for (Object[] issue : ctx.issues) {
            if ("Q06_REFERENCED_DELETION".equals(issue[3]) && issue[10] != null) {
                Work affected = ctx.itemsById.get(String.valueOf(issue[10]));
                if (affected != null && "UNCHANGED".equals(affected.state)) {
                    continue;
                }
            }
            jdbc.update("""
                    INSERT INTO eam_quality_issue (id, org_id, batch_id, rule_code, severity, state, message, source_file_id,
                        sheet_id, row_no, page_no, item_id, detail_json, created_at) VALUES (?, ?, ?, ?, ?, 'OPEN', ?, ?, ?, ?, ?, ?, ?, ?)
                    """, issue);
        }
    }

    private String resolveLinkState(Ctx ctx, LinkWork lw) {
        if (lw.targetItemId != null || lw.targetId != null) return "READY";
        return "PENDING";
    }

    private void createSlidesIssues(Ctx ctx) {
        for (Map<String, Object> slide : ctx.slideTexts) {
            String text = String.valueOf(slide.getOrDefault("text", ""));
            String fileName = String.valueOf(slide.getOrDefault("fileName", ""));
            String lower = fileName.toLowerCase(Locale.ROOT);
            if (lower.contains("cpc") || fileName.contains("市场")) {
                compareSlideCounts(ctx, text, fileName);
            }
        }
        // Duplicate file names with different content across the batch are recorded for review.
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT file_name, COUNT(DISTINCT sha256) AS c FROM eam_source_file WHERE org_id = ? AND batch_id = ?
                GROUP BY file_name HAVING COUNT(DISTINCT sha256) > 1
                """, ctx.orgId, ctx.batchId);
        for (var row : rows) {
            issue(ctx, "REVIEW", "Q09_VERSION_VARIANT", "同名文件存在不同内容版本：" + row.get("file_name") + "，请按适用范围确认",
                    null, null, null, null, null, Map.of("fileName", row.get("file_name"), "variants", row.get("c")));
        }
    }

    private void issue(Ctx ctx, String severity, String rule, String message, String fileId, String sheetId,
                       Integer rowNo, String itemId, Integer pageNo, Object detail) {
        ctx.issueCounter.merge(rule, 1, Integer::sum);
        Object[] row = new Object[13];
        row[0] = UUID.randomUUID().toString();
        row[1] = ctx.orgId;
        row[2] = ctx.batchId;
        row[3] = rule;
        row[4] = severity;
        row[5] = message.length() > 1900 ? message.substring(0, 1900) : message;
        row[6] = fileId;
        row[7] = sheetId;
        row[8] = rowNo;
        row[9] = pageNo;
        row[10] = itemId;
        row[11] = detail == null ? null : data.encode(detail);
        row[12] = now();
        ctx.issues.add(row);
    }

    // ---------------------------------------------------------------- query, decisions, review & publish

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String strip(String value) {
        return value == null ? "" : value.strip();
    }

    private static String truncate(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String sha256(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(md.digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String canonical(Object value) {
        if (value == null) return "null";
        if (value instanceof Map<?, ?> map) {
            var keys = new ArrayList<>(map.keySet());
            keys.sort(Comparator.comparing(String::valueOf));
            var sb = new StringBuilder("{");
            for (Object key : keys) {
                sb.append(key).append(":").append(canonical(map.get(key))).append(",");
            }
            return sb.append("}").toString();
        }
        if (value instanceof List<?> list) {
            var sb = new StringBuilder("[");
            for (Object item : list) sb.append(canonical(item)).append(",");
            return sb.append("]").toString();
        }
        if (value instanceof Number number) return String.valueOf(number.doubleValue());
        return String.valueOf(value);
    }

    private BatchRow batch(String org, String id) {
        return data.jdbc.query("SELECT * FROM eam_import_batch WHERE org_id = ? AND id = ?",
                this::batchRow, org, id).stream().findFirst()
                .orElseThrow(() -> error(NOT_FOUND, "Import batch not found"));
    }

    private BatchRow batchRow(ResultSet rs, int row) throws SQLException {
        return new BatchRow(rs.getString("id"), rs.getString("org_id"), rs.getString("source_set"),
                rs.getString("package_version"), rs.getString("mode"), rs.getString("topic"), rs.getString("scope_key"),
                rs.getString("reason"), rs.getString("creator_id"), rs.getString("base_baseline_id"),
                rs.getString("state"), rs.getString("phase"), rs.getInt("revision"), rs.getString("package_hash"),
                rs.getInt("file_count"), rs.getInt("slide_count"), rs.getInt("sheet_count"), rs.getInt("item_count"),
                rs.getInt("link_count"), rs.getInt("issue_count"), rs.getInt("error_count"), rs.getString("stats_json"),
                rs.getString("published_baseline_id"), rs.getString("error_message"),
                rs.getObject("created_at", OffsetDateTime.class), rs.getObject("updated_at", OffsetDateTime.class));
    }

    private void requireBatchAccess(CurrentUser actor, BatchRow batch) {
        if (!actor.orgId().equals(batch.orgId())) {
            throw error(NOT_FOUND, "Import batch not found");
        }
        if ("VIEWER".equals(actor.role()) && !"PUBLISHED".equals(batch.state()) && !"NO_CHANGE".equals(batch.state())) {
            throw error(FORBIDDEN, "Viewer can only read published import batches");
        }
    }

    List<Map<String, Object>> batches(CurrentUser actor, int limit) {
        int safe = Math.min(Math.max(limit, 1), 200);
        return jdbc.query("""
                SELECT b.*, u.display_name AS creator_name FROM eam_import_batch b
                LEFT JOIN eam_user u ON u.id = b.creator_id WHERE b.org_id = ?
                ORDER BY b.created_at DESC, b.id LIMIT ?
                """, (rs, row) -> batchView(batchRow(rs, row), rs.getString("creator_name")), actor.orgId(), safe);
    }

    Map<String, Object> detail(CurrentUser actor, String id) {
        BatchRow b = batch(actor.orgId(), id);
        requireBatchAccess(actor, b);
        var view = batchView(b, null);
        view.put("stats", b.statsJson() == null ? Map.of() : parseJson(b.statsJson()));
        view.put("files", collection(actor, id, "files", Map.of()));
        view.put("sheets", collection(actor, id, "sheets", Map.of()));
        view.put("reviews", collection(actor, id, "reviews", Map.of()));
        view.put("submissions", collection(actor, id, "submissions", Map.of()));
        view.put("allowedActions", allowedActions(b.state()));
        return view;
    }

    private List<String> allowedActions(String state) {
        return switch (state) {
            case "READY", "NEEDS_ACTION", "RETURNED" -> List.of("SUBMIT");
            case "IN_REVIEW" -> List.of("REVIEW");
            case "PUBLISHED", "NO_CHANGE" -> List.of("RESTORE");
            default -> List.of();
        };
    }

    private Map<String, Object> batchView(BatchRow b, String creatorName) {
        var map = new LinkedHashMap<String, Object>();
        map.put("id", b.id());
        map.put("sourceSet", b.sourceSet());
        map.put("packageVersion", b.packageVersion());
        map.put("mode", b.mode());
        map.put("topic", b.topic());
        map.put("scopeKey", b.scopeKey());
        map.put("reason", b.reason());
        map.put("creatorId", b.creatorId());
        if (creatorName != null) map.put("creatorName", creatorName);
        map.put("baseBaselineId", b.baseBaselineId());
        map.put("state", b.state());
        map.put("phase", b.phase());
        map.put("revision", b.revision());
        map.put("packageHash", b.packageHash());
        map.put("fileCount", b.fileCount());
        map.put("slideCount", b.slideCount());
        map.put("sheetCount", b.sheetCount());
        map.put("itemCount", b.itemCount());
        map.put("linkCount", b.linkCount());
        map.put("issueCount", b.issueCount());
        map.put("errorCount", b.errorCount());
        map.put("publishedBaselineId", b.publishedBaselineId());
        map.put("errorMessage", b.errorMessage());
        map.put("createdAt", b.createdAt());
        map.put("updatedAt", b.updatedAt());
        return map;
    }

    private Object parseJson(String json) {
        try {
            return data.json.readValue(json, Object.class);
        } catch (Exception ex) {
            return json;
        }
    }

    List<Map<String, Object>> collection(CurrentUser actor, String id, String type, Map<String, String> params) {
        BatchRow b = batch(actor.orgId(), id);
        requireBatchAccess(actor, b);
        String org = b.orgId();
        String q = params.getOrDefault("q", "").strip().toLowerCase(Locale.ROOT);
        return switch (type) {
            case "files" -> jdbc.queryForList("""
                    SELECT id, relative_path, file_name, sha256, size_bytes, media_kind, topic, state, error_message,
                        sheet_count, page_count, created_at FROM eam_source_file WHERE org_id = ? AND batch_id = ?
                    ORDER BY relative_path, id""", org, id).stream().map(this::camel).toList();
            case "sheets" -> jdbc.queryForList("""
                    SELECT s.id, s.file_id, f.file_name, f.relative_path, s.sheet_no, s.sheet_name, s.template_key,
                        s.header_row, s.row_count, s.state FROM eam_source_sheet s
                    JOIN eam_source_file f ON f.id = s.file_id WHERE s.org_id = ? AND s.batch_id = ?
                    ORDER BY f.relative_path, s.sheet_no""", org, id).stream().map(this::camel).toList();
            case "rows" -> jdbc.queryForList("""
                    SELECT id, sheet_id, row_no, category, disposition, reason, item_id, cells_json, created_at
                    FROM eam_source_row WHERE org_id = ? AND batch_id = ? AND (? = '' OR category = ?) AND (? = '' OR sheet_id = ?)
                    ORDER BY sheet_id, row_no LIMIT 2000""", org, id, params.getOrDefault("category", ""), params.getOrDefault("category", ""),
                            params.getOrDefault("sheetId", ""), params.getOrDefault("sheetId", ""))
                    .stream().map(row -> decodeField(camel(row), "cellsJson", "cells")).toList();
            case "supplements" -> jdbc.queryForList("""
                    SELECT id, file_id, sheet_id, kind, data_json, source_loc, reason, created_at
                    FROM eam_source_supplement WHERE org_id = ? AND batch_id = ? AND (? = '' OR kind = ?)
                    ORDER BY kind, created_at LIMIT 2000""", org, id, params.getOrDefault("kind", ""), params.getOrDefault("kind", ""))
                    .stream().map(row -> decodeField(camel(row), "dataJson", "data")).toList();
            case "slides" -> jdbc.queryForList("""
                    SELECT s.id, s.file_id, f.file_name, f.topic, s.page_no, s.title, s.page_kind, s.text_content,
                        s.elements_json, s.state FROM eam_source_slide s JOIN eam_source_file f ON f.id = s.file_id
                    WHERE s.org_id = ? AND s.batch_id = ? AND (? = '' OR s.file_id = ?)
                    ORDER BY f.relative_path, s.page_no LIMIT 1200""", org, id, params.getOrDefault("fileId", ""), params.getOrDefault("fileId", ""))
                    .stream().map(row -> decodeField(camel(row), "elementsJson", "elements")).toList();
            case "items" -> jdbc.queryForList("""
                    SELECT * FROM eam_batch_item WHERE org_id = ? AND batch_id = ?
                        AND (? = '' OR asset_type = ?) AND (? = '' OR state = ?) AND (? = '' OR action = ?)
                    ORDER BY asset_type, code, id LIMIT 20000""", org, id,
                            params.getOrDefault("type", ""), params.getOrDefault("type", ""),
                            params.getOrDefault("state", ""), params.getOrDefault("state", ""),
                            params.getOrDefault("action", ""), params.getOrDefault("action", ""))
                    .stream().map(this::itemView).filter(item -> q.isEmpty() || String.valueOf(item.get("name")).toLowerCase(Locale.ROOT).contains(q)
                            || String.valueOf(item.get("code")).toLowerCase(Locale.ROOT).contains(q)).toList();
            case "links" -> jdbc.queryForList("""
                    SELECT l.*, s.name AS source_name, s.asset_type AS source_type, t.name AS target_name,
                        t.asset_type AS target_type, a.asset_name AS target_asset_name
                    FROM eam_batch_link l JOIN eam_batch_item s ON s.id = l.source_item_id
                    LEFT JOIN eam_batch_item t ON t.id = l.target_item_id
                    LEFT JOIN eam_asset_version a ON a.org_id = l.org_id AND a.asset_id = l.target_id
                        AND a.version_number = (SELECT current_version FROM eam_asset WHERE org_id = l.org_id AND id = l.target_id)
                    WHERE l.org_id = ? AND l.batch_id = ? ORDER BY l.relation_type, l.source_item_id LIMIT 40000""", org, id)
                    .stream().map(this::linkView).filter(row -> q.isEmpty() || String.valueOf(row).toLowerCase(Locale.ROOT).contains(q)).toList();
            case "issues" -> jdbc.queryForList("""
                    SELECT * FROM eam_quality_issue WHERE org_id = ? AND batch_id = ?
                        AND (? = '' OR severity = ?) AND (? = '' OR state = ?) AND (? = '' OR rule_code = ?)
                    ORDER BY CASE severity WHEN 'ERROR' THEN 1 WHEN 'REVIEW' THEN 2 ELSE 3 END, created_at, id LIMIT 30000""",
                            org, id, params.getOrDefault("severity", ""), params.getOrDefault("severity", ""),
                            params.getOrDefault("state", ""), params.getOrDefault("state", ""),
                            params.getOrDefault("rule", ""), params.getOrDefault("rule", ""))
                    .stream().map(row -> {
                        var map = decodeField(camel(row), "detailJson", "detail");
                        map = decodeField(map, "resolutionJson", "resolution");
                        return map;
                    }).filter(row -> q.isEmpty() || String.valueOf(row.get("message")).toLowerCase(Locale.ROOT).contains(q)).toList();
            case "submissions" -> jdbc.queryForList("""
                    SELECT id, batch_id, round_number, base_baseline_id, digest, state, reason, created_at
                    FROM eam_batch_submission WHERE org_id = ? AND batch_id = ? ORDER BY round_number DESC""", org, id)
                    .stream().map(this::camel).toList();
            case "reviews" -> jdbc.queryForList("""
                    SELECT * FROM eam_batch_review WHERE org_id = ? AND batch_id = ? ORDER BY round_number DESC, created_at DESC""", org, id)
                    .stream().map(this::camel).toList();
            case "diff" -> {
                var list = currencyDiff(org, id);
                yield list;
            }
            case "file" -> jdbc.queryForList("SELECT * FROM eam_source_file WHERE org_id = ? AND id = ?", org, params.get("fileId"))
                    .stream().map(this::camel).toList();
            default -> throw error(BAD_REQUEST, "未知的导入明细类型：" + type);
        };
    }

    private List<Map<String, Object>> currencyDiff(String org, String batchId) {
        return jdbc.queryForList("""
                SELECT i.*, s.row_no AS src_row, f.file_name FROM eam_batch_item i
                LEFT JOIN eam_source_row s ON s.id = i.source_row_id
                LEFT JOIN eam_source_file f ON f.id = i.source_file_id
                WHERE i.org_id = ? AND i.batch_id = ? AND i.action IN ('NEW','UPDATE','DELETE') AND i.state = 'READY'
                ORDER BY i.asset_type, i.code LIMIT 20000""", org, batchId).stream().map(this::itemView).toList();
    }

    private Map<String, Object> camel(Map<String, Object> row) {
        var map = new LinkedHashMap<String, Object>();
        for (var e : row.entrySet()) {
            String key = e.getKey().toLowerCase(Locale.ROOT);
            String camel = java.util.Arrays.stream(key.split("_")).map(part -> part.isEmpty() ? part
                    : Character.toUpperCase(part.charAt(0)) + part.substring(1)).reduce("", String::concat);
            camel = Character.toLowerCase(camel.charAt(0)) + camel.substring(1);
            map.put(camel, e.getValue());
        }
        return map;
    }

    private Map<String, Object> decodeField(Map<String, Object> row, String key, String target) {
        Object value = row.get(key);
        if (value instanceof String s && !s.isBlank()) row.put(target, parseJson(s));
        return row;
    }

    private Map<String, Object> itemView(Map<String, Object> row) {
        var map = new LinkedHashMap<String, Object>();
        map.put("id", row.get("id"));
        map.put("assetId", row.get("asset_id"));
        map.put("batchId", row.get("batch_id"));
        map.put("domain", row.get("domain"));
        map.put("type", row.get("asset_type"));
        map.put("level", row.get("level"));
        map.put("code", row.get("code"));
        map.put("name", row.get("name"));
        map.put("action", row.get("action"));
        map.put("state", row.get("state"));
        map.put("baseVersion", row.get("base_version"));
        map.put("sourceKey", row.get("source_key"));
        map.put("parentRef", row.get("parent_ref"));
        map.put("rowNo", row.get("row_no"));
        map.put("fileId", row.get("source_file_id"));
        map.put("sheetId", row.get("sheet_id"));
        map.put("issueCount", row.get("issue_count"));
        map.put("attributes", slimAttributes(row.get("attributes_json")));
        map.put("before", row.get("before_json") == null ? null : slimAttributes(row.get("before_json")));
        map.put("diff", row.get("diff_json") == null ? null : parseJson(String.valueOf(row.get("diff_json"))));
        map.put("updatedAt", row.get("updated_at"));
        return map;
    }

    @SuppressWarnings("unchecked")
    private Object slimAttributes(Object raw) {
        if (raw == null) return null;
        Object parsed = parseJson(String.valueOf(raw));
        if (parsed instanceof Map<?, ?> map) {
            var copy = new LinkedHashMap<String, Object>((Map<String, Object>) map);
            copy.remove("raw");
            return copy;
        }
        return parsed;
    }

    private Map<String, Object> linkView(Map<String, Object> row) {
        var map = new LinkedHashMap<String, Object>();
        map.put("id", row.get("id"));
        map.put("sourceItemId", row.get("source_item_id"));
        map.put("sourceName", row.get("source_name"));
        map.put("sourceType", row.get("source_type"));
        map.put("targetRef", row.get("target_ref"));
        map.put("targetItemId", row.get("target_item_id"));
        map.put("targetId", row.get("target_id"));
        map.put("targetName", row.get("target_name") != null ? row.get("target_name") : row.get("target_asset_name"));
        map.put("targetType", row.get("target_type"));
        map.put("relationKey", row.get("relation_key"));
        map.put("relationType", row.get("relation_type"));
        map.put("sourceRelationId", row.get("source_relation_id"));
        map.put("relationName", row.get("relation_name"));
        map.put("rawType", row.get("raw_type"));
        map.put("metadata", row.get("metadata_json") == null ? null : parseJson(String.valueOf(row.get("metadata_json"))));
        map.put("sourceLoc", row.get("source_loc"));
        map.put("state", row.get("state"));
        return map;
    }

    record DecisionRequest(List<String> issueIds, String action, String reason, String targetId, String field, Object value) {}
    record PatchItemRequest(Integer revision, String name, Map<String, Object> attributes, String reason) {}
    record ActionRequest(String action, String comment) {}
    record ReviewRequest(String decision, String comment, String digest) {}

    @Transactional
    public Map<String, Object> decide(CurrentUser actor, String batchId, DecisionRequest request) {
        BatchRow batch = batch(actor.orgId(), batchId);
        if (Set.of("PUBLISHED", "NO_CHANGE", "IN_REVIEW").contains(batch.state())) {
            throw error(CONFLICT, "当前批次状态不允许继续修改：" + batch.state());
        }
        if (request == null || request.issueIds() == null || request.issueIds().isEmpty() || request.action() == null) {
            throw error(BAD_REQUEST, "请提供问题列表和处理动作");
        }
        String action = request.action().strip().toUpperCase(Locale.ROOT);
        String reason = request.reason() == null || request.reason().isBlank() ? "人工裁决" : request.reason().strip();
        int handled = 0;
        for (String issueId : request.issueIds()) {
            var rows = jdbc.queryForList("SELECT * FROM eam_quality_issue WHERE org_id = ? AND batch_id = ? AND id = ?",
                    batch.orgId(), batch.id(), issueId);
            if (rows.isEmpty()) continue;
            var issue = rows.get(0);
            String state = String.valueOf(issue.get("state"));
            if ("RESOLVED".equals(state)) continue;
            String itemId = issue.get("item_id") == null ? null : String.valueOf(issue.get("item_id"));
            switch (action) {
                case "RESOLVE", "ACK", "KEEP_ITEM" -> {
                    if ("KEEP_ITEM".equals(action) && itemId != null) {
                        Boolean existing = jdbc.queryForObject("""
                                SELECT EXISTS (SELECT 1 FROM eam_asset WHERE org_id = ? AND domain = 'BUSINESS' AND asset_type = (
                                    SELECT asset_type FROM eam_batch_item WHERE id = ?) AND code = (
                                    SELECT code FROM eam_batch_item WHERE id = ?))
                                """, Boolean.class, batch.orgId(), itemId, itemId);
                        jdbc.update("UPDATE eam_batch_item SET action = ?, state = 'READY', updated_at = ? WHERE id = ?",
                                Boolean.TRUE.equals(existing) ? "UPDATE" : "NEW", now(), itemId);
                    }
                    jdbc.update("UPDATE eam_quality_issue SET state = 'RESOLVED', resolution_json = ?, resolved_by = ?, resolved_at = ? WHERE id = ?",
                            data.encode(Map.of("action", action, "reason", reason)), actor.id(), now(), issueId);
                    handled++;
                }
                case "SKIP_ITEM", "EXCLUDE_ROW", "IGNORE" -> {
                    if (itemId != null) {
                        jdbc.update("UPDATE eam_batch_item SET action = 'SKIP', state = 'SKIPPED', updated_at = ? WHERE id = ?", now(), itemId);
                        jdbc.update("UPDATE eam_source_row SET disposition = 'SKIPPED' WHERE org_id = ? AND item_id = ?", batch.orgId(), itemId);
                    }
                    jdbc.update("UPDATE eam_quality_issue SET state = 'RESOLVED', resolution_json = ?, resolved_by = ?, resolved_at = ? WHERE id = ?",
                            data.encode(Map.of("action", action, "reason", reason)), actor.id(), now(), issueId);
                    handled++;
                }
                case "APPLY" -> {
                    if (itemId != null && request.field() != null) {
                        var itemRows = jdbc.queryForList("SELECT attributes_json, name FROM eam_batch_item WHERE org_id = ? AND id = ?", batch.orgId(), itemId);
                        if (!itemRows.isEmpty()) {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> attrs = new LinkedHashMap<>((Map<String, Object>) parseJson(String.valueOf(itemRows.get(0).get("attributes_json"))));
                            attrs.put(request.field(), request.value());
                            jdbc.update("UPDATE eam_batch_item SET attributes_json = ?, state = 'READY', updated_at = ? WHERE id = ?",
                                    data.encode(attrs), now(), itemId);
                        }
                    }
                    jdbc.update("UPDATE eam_quality_issue SET state = 'RESOLVED', resolution_json = ?, resolved_by = ?, resolved_at = ? WHERE id = ?",
                            data.encode(Map.of("action", action, "reason", reason, "field", orEmpty(request.field()), "value", request.value())),
                            actor.id(), now(), issueId);
                    handled++;
                }
                default -> throw error(BAD_REQUEST, "未知的问题处理动作：" + action);
            }
        }
        refreshItemIssues(batch.orgId(), batch.id());
        int openErrors = count("SELECT COUNT(*) FROM eam_quality_issue WHERE org_id = ? AND batch_id = ? AND severity = 'ERROR' AND state = 'OPEN'", ctxOf(batch));
        int openIssues = count("SELECT COUNT(*) FROM eam_quality_issue WHERE org_id = ? AND batch_id = ? AND state = 'OPEN'", ctxOf(batch));
        int totalIssues = count("SELECT COUNT(*) FROM eam_quality_issue WHERE org_id = ? AND batch_id = ?", ctxOf(batch));
        jdbc.update("UPDATE eam_import_batch SET state = ?, error_count = ?, issue_count = ?, revision = revision + 1, updated_at = ? WHERE id = ?",
                openErrors > 0 ? "NEEDS_ACTION" : "READY", openErrors, totalIssues, now(), batch.id());
        data.audit(actor, "IMPORT_DECISIONS_APPLIED", "IMPORT_BATCH", batch.id(), Map.of("action", action, "handled", handled, "reason", reason));
        return detail(actor, batch.id());
    }

    private Ctx ctxOf(BatchRow batch) {
        Ctx ctx = new Ctx();
        ctx.orgId = batch.orgId();
        ctx.batchId = batch.id();
        return ctx;
    }

    private void refreshItemIssues(String org, String batchId) {
        jdbc.update("""
                UPDATE eam_batch_item SET issue_count = (
                    SELECT COUNT(*) FROM eam_quality_issue q WHERE q.org_id = eam_batch_item.org_id
                        AND q.batch_id = eam_batch_item.batch_id AND q.item_id = eam_batch_item.id
                        AND q.state = 'OPEN' AND q.severity = 'ERROR')
                WHERE org_id = ? AND batch_id = ?
                """, org, batchId);
    }

    @Transactional
    public Map<String, Object> patchItem(CurrentUser actor, String batchId, String itemId, PatchItemRequest request) {
        BatchRow batch = batch(actor.orgId(), batchId);
        if (Set.of("PUBLISHED", "NO_CHANGE", "IN_REVIEW").contains(batch.state())) {
            throw error(CONFLICT, "当前批次状态不允许修改资产：" + batch.state());
        }
        var rows = jdbc.queryForList("SELECT * FROM eam_batch_item WHERE org_id = ? AND batch_id = ? AND id = ?",
                batch.orgId(), batch.id(), itemId);
        if (rows.isEmpty()) throw error(NOT_FOUND, "Import item not found");
        var row = rows.get(0);
        String name = request.name() == null || request.name().isBlank() ? String.valueOf(row.get("name")) : request.name().strip();
        @SuppressWarnings("unchecked")
        Map<String, Object> attrs = new LinkedHashMap<>((Map<String, Object>) parseJson(String.valueOf(row.get("attributes_json"))));
        if (request.attributes() != null) {
            for (var e : request.attributes().entrySet()) {
                if (e.getValue() != null) attrs.put(e.getKey(), e.getValue());
            }
        }
        String action = String.valueOf(row.get("action"));
        String state = "DELETE".equals(action) ? "BLOCKED" : "READY";
        jdbc.update("""
                UPDATE eam_batch_item SET name = ?, attributes_json = ?, state = ?, updated_at = ? WHERE org_id = ? AND id = ?
                """, name, data.encode(attrs), state, now(), batch.orgId(), itemId);
        data.audit(actor, "IMPORT_ITEM_EDITED", "IMPORT_BATCH", batch.id(), Map.of("itemId", itemId, "name", name));
        jdbc.update("UPDATE eam_import_batch SET revision = revision + 1, state = CASE WHEN state = 'NEEDS_ACTION' THEN 'NEEDS_ACTION' ELSE 'READY' END, updated_at = ? WHERE id = ?",
                now(), batch.id());
        return detail(actor, batch.id());
    }

    @Transactional
    public Map<String, Object> action(CurrentUser actor, String batchId, ActionRequest request) {
        BatchRow batch = batch(actor.orgId(), batchId);
        String action = request == null || request.action() == null ? "" : request.action().strip().toUpperCase(Locale.ROOT);
        switch (action) {
            case "SUBMIT" -> {
                if (!List.of("READY", "RETURNED").contains(batch.state()) && !"NEEDS_ACTION".equals(batch.state())) {
                    throw error(CONFLICT, "当前批次状态无法提交：" + batch.state());
                }
                return submitInternal(actor, batch, request.comment());
            }
            case "REBASE" -> {
                if (Set.of("PUBLISHED", "NO_CHANGE", "IN_REVIEW").contains(batch.state())) {
                    throw error(CONFLICT, "当前批次状态无法重新基于基线");
                }
                String current = data.baseline(batch.orgId(), true);
                jdbc.update("UPDATE eam_import_batch SET base_baseline_id = ?, revision = revision + 1, updated_at = ? WHERE id = ?",
                        current, now(), batch.id());
                data.audit(actor, "IMPORT_REBASED", "IMPORT_BATCH", batch.id(), Map.of("baselineId", String.valueOf(current)));
                return detail(actor, batch.id());
            }
            case "CANCEL" -> {
                if (List.of("PUBLISHED", "NO_CHANGE").contains(batch.state())) {
                    throw error(CONFLICT, "已生效批次不能取消");
                }
                jdbc.update("UPDATE eam_import_batch SET state = 'CANCELLED', revision = revision + 1, updated_at = ? WHERE id = ?",
                        now(), batch.id());
                data.audit(actor, "IMPORT_CANCELLED", "IMPORT_BATCH", batch.id(), Map.of("comment", orEmpty(request.comment())));
                return detail(actor, batch.id());
            }
            case "RETRY" -> {
                if ("FAILED".equals(batch.state())) {
                    jdbc.update("UPDATE eam_import_batch SET state = 'NEEDS_ACTION', phase = 'PARSE', error_message = NULL, updated_at = ? WHERE id = ?",
                            now(), batch.id());
                }
                return detail(actor, batch.id());
            }
            default -> throw error(BAD_REQUEST, "未知的批次动作：" + action);
        }
    }

    private Map<String, Object> submitInternal(CurrentUser actor, BatchRow batch, String comment) {
        int openErrors = count("SELECT COUNT(*) FROM eam_quality_issue WHERE org_id = ? AND batch_id = ? AND severity = 'ERROR' AND state = 'OPEN'", ctxOf(batch));
        if (openErrors > 0) {
            throw error(UNPROCESSABLE_ENTITY, "仍有 " + openErrors + " 条错误级别问题未处理，不能提交评审");
        }
        String currentBaseline = data.baseline(batch.orgId(), true);
        if (batch.baseBaselineId() != null && !Objects.equals(batch.baseBaselineId(), currentBaseline)) {
            throw error(CONFLICT, "参考基线已变化，请先执行 REBASE 后再提交");
        }
        if (batch.baseBaselineId() == null) {
            jdbc.update("UPDATE eam_import_batch SET base_baseline_id = ? WHERE id = ?", currentBaseline, batch.id());
        }
        refreshItemIssues(batch.orgId(), batch.id());
        var items = jdbc.queryForList("""
                SELECT * FROM eam_batch_item WHERE org_id = ? AND batch_id = ? AND state = 'READY'
                    AND action IN ('NEW','UPDATE') ORDER BY asset_type, code, id
                """, batch.orgId(), batch.id());
        var links = jdbc.queryForList("""
                SELECT l.* FROM eam_batch_link l JOIN eam_batch_item i ON i.id = l.source_item_id
                WHERE l.org_id = ? AND l.batch_id = ? AND i.state = 'READY' AND i.action IN ('NEW','UPDATE')
                    AND l.state = 'READY' ORDER BY l.source_item_id, l.relation_type, l.relation_key
                """, batch.orgId(), batch.id());
        if (items.isEmpty() && links.isEmpty()) {
            jdbc.update("UPDATE eam_import_batch SET state = 'NO_CHANGE', published_baseline_id = ?, revision = revision + 1, updated_at = ? WHERE id = ?",
                    currentBaseline, now(), batch.id());
            data.audit(actor, "IMPORT_NO_CHANGE", "IMPORT_BATCH", batch.id(), Map.of("baseBaselineId", String.valueOf(currentBaseline)));
            return detail(actor, batch.id());
        }
        var snapshotItems = new ArrayList<Map<String, Object>>();
        for (var item : items) {
            var view = itemView(item);
            snapshotItems.add(view);
        }
        var snapshotLinks = new ArrayList<Map<String, Object>>();
        for (var link : links) {
            var view = linkView(link);
            snapshotLinks.add(view);
        }
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("batchId", batch.id());
        snapshot.put("baseBaselineId", currentBaseline);
        snapshot.put("items", snapshotItems);
        snapshot.put("links", snapshotLinks);
        String snapshotJson = data.encode(snapshot);
        String digest = sha256(snapshotJson.getBytes(StandardCharsets.UTF_8));
        Integer maxRound = jdbc.queryForObject("SELECT COALESCE(MAX(round_number), 0) FROM eam_batch_submission WHERE org_id = ? AND batch_id = ?",
                Integer.class, batch.orgId(), batch.id());
        int round = (maxRound == null ? 0 : maxRound) + 1;
        jdbc.update("""
                INSERT INTO eam_batch_submission (id, org_id, batch_id, round_number, base_baseline_id, digest, snapshot_json, state, reason, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING_REVIEW', ?, ?)
                """, UUID.randomUUID().toString(), batch.orgId(), batch.id(), round, currentBaseline, digest, snapshotJson,
                comment == null ? batch.reason() : comment, now());
        jdbc.update("UPDATE eam_import_batch SET state = 'IN_REVIEW', phase = 'REVIEW', revision = revision + 1, updated_at = ? WHERE id = ?",
                now(), batch.id());
        data.audit(actor, "IMPORT_SUBMITTED", "IMPORT_BATCH", batch.id(), Map.of("round", round, "digest", digest,
                "items", snapshotItems.size(), "links", snapshotLinks.size()));
        return detail(actor, batch.id());
    }

    @Transactional
    public Map<String, Object> review(CurrentUser actor, String batchId, ReviewRequest request) {
        BatchRow batch = batch(actor.orgId(), batchId);
        if (actor.id().equals(batch.creatorId())) {
            throw error(FORBIDDEN, "批次创建人不能审批本人提交的导入批次");
        }
        if (!"IN_REVIEW".equals(batch.state())) {
            throw error(CONFLICT, "当前批次不在待评审状态：" + batch.state());
        }
        String decision = request == null || request.decision() == null ? "" : request.decision().strip().toUpperCase(Locale.ROOT);
        if (!List.of("APPROVE", "RETURN").contains(decision)) {
            throw error(BAD_REQUEST, "评审决定必须为 APPROVE 或 RETURN");
        }
        String comment = request.comment() == null ? "" : request.comment().strip();
        var subs = jdbc.queryForList("""
                SELECT * FROM eam_batch_submission WHERE org_id = ? AND batch_id = ? ORDER BY round_number DESC LIMIT 1
                """, batch.orgId(), batch.id());
        if (subs.isEmpty()) throw error(CONFLICT, "批次缺少提交快照");
        var sub = subs.get(0);
        int round = ((Number) sub.get("round_number")).intValue();
        String digest = String.valueOf(sub.get("digest"));
        if (request.digest() != null && !request.digest().isBlank() && !request.digest().equals(digest)) {
            throw error(CONFLICT, "提交快照摘要不一致，请刷新后复核");
        }
        jdbc.update("""
                INSERT INTO eam_batch_review (id, org_id, batch_id, round_number, unit_key, reviewer_id, decision, comment, digest, created_at)
                VALUES (?, ?, ?, ?, 'ALL', ?, ?, ?, ?, ?)
                """, UUID.randomUUID().toString(), batch.orgId(), batch.id(), round, actor.id(), decision,
                comment.length() > 1900 ? comment.substring(0, 1900) : comment, digest, now());
        if ("RETURN".equals(decision)) {
            jdbc.update("UPDATE eam_batch_submission SET state = 'RETURNED' WHERE id = ?", sub.get("id"));
            jdbc.update("UPDATE eam_import_batch SET state = 'RETURNED', phase = 'REVIEW', revision = revision + 1, updated_at = ? WHERE id = ?",
                    now(), batch.id());
            data.audit(actor, "IMPORT_RETURNED", "IMPORT_BATCH", batch.id(), Map.of("round", round, "comment", comment));
            return detail(actor, batch.id());
        }
        jdbc.update("UPDATE eam_batch_submission SET state = 'APPROVED' WHERE id = ?", sub.get("id"));
        publishBatch(actor, batch, sub);
        return detail(actor, batch.id());
    }

    private void publishBatch(CurrentUser actor, BatchRow batch, Map<String, Object> submission) {
        String org = batch.orgId();
        String currentBaseline = data.baseline(org, true);
        String subBaseline = submission.get("base_baseline_id") == null ? null : String.valueOf(submission.get("base_baseline_id"));
        if (!Objects.equals(currentBaseline, subBaseline)) {
            jdbc.update("UPDATE eam_import_batch SET state = 'CONFLICT', phase = 'RELEASE', error_message = ?, revision = revision + 1, updated_at = ? WHERE id = ?",
                    "参考基线已变化，请重新基于最新基线校验", now(), batch.id());
            data.audit(actor, "IMPORT_CONFLICT", "IMPORT_BATCH", batch.id(), Map.of("reason", "REFERENCE_BASELINE_CHANGED"));
            return;
        }
        Map<String, Object> snapshot = parseJsonMap(String.valueOf(submission.get("snapshot_json")));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) snapshot.getOrDefault("items", List.of());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> links = (List<Map<String, Object>>) snapshot.getOrDefault("links", List.of());
        if (items.isEmpty() && links.isEmpty()) {
            jdbc.update("UPDATE eam_import_batch SET state = 'NO_CHANGE', published_baseline_id = ?, updated_at = ? WHERE id = ?",
                    currentBaseline, now(), batch.id());
            return;
        }
        OffsetDateTime ts = now();
        Map<String, Object[]> existingAssets = new HashMap<>();
        jdbc.query("SELECT id, code, asset_type, current_version FROM eam_asset WHERE org_id = ? AND domain = 'BUSINESS'",
                rs -> { existingAssets.put(rs.getString("code"), new Object[] {rs.getString("id"), rs.getString("asset_type"), rs.getInt("current_version")}); }, org);
        Map<String, String> identityIds = new HashMap<>();
        jdbc.query("SELECT id, asset_type, scope_key, source_key FROM eam_source_identity WHERE org_id = ? AND source_set = ?",
                rs -> { identityIds.put(rs.getString("asset_type") + "|" + rs.getString("scope_key") + "|" + rs.getString("source_key"), rs.getString("id")); },
                org, batch.sourceSet());
        var assetInserts = new ArrayList<Object[]>();
        var assetUpdates = new ArrayList<Object[]>();
        var versionInserts = new ArrayList<Object[]>();
        var identityInserts = new ArrayList<Object[]>();
        var identityUpdates = new ArrayList<Object[]>();
        var identityInsertMap = new LinkedHashMap<String, Object[]>();
        var identityUpdateMap = new LinkedHashMap<String, Object[]>();
        Map<String, String> itemAssetIds = new HashMap<>();
        Map<String, Integer> publishedVersion = new HashMap<>();
        String batchScope = batch.scopeKey() == null ? "" : batch.scopeKey();
        for (Map<String, Object> item : items) {
            String itemId = String.valueOf(item.get("id"));
            String assetId = String.valueOf(item.get("assetId"));
            String type = String.valueOf(item.get("type"));
            String code = String.valueOf(item.get("code"));
            String name = String.valueOf(item.get("name"));
            String action = String.valueOf(item.get("action"));
            String attrsJson = data.encode(item.get("attributes"));
            Object[] existing = existingAssets.get(code);
            int version;
            if (existing == null) {
                if ("DELETE".equals(action)) continue;
                version = 1;
                assetInserts.add(new Object[] {assetId, org, type, code, version});
                existingAssets.put(code, new Object[] {assetId, type, version});
            } else {
                String existingId = String.valueOf(existing[0]);
                if (!String.valueOf(existing[1]).equals(type)) {
                    throw error(CONFLICT, "编码 " + code + " 已存在且类型不同，发布中止");
                }
                assetId = existingId;
                if ("DELETE".equals(action)) continue;
                version = ((Number) existing[2]).intValue() + 1;
                assetUpdates.add(new Object[] {version, org, assetId});
                existingAssets.put(code, new Object[] {assetId, type, version});
            }
            itemAssetIds.put(itemId, assetId);
            publishedVersion.put(assetId, version);
            versionInserts.add(new Object[] {org, assetId, version, name, attrsJson, ts});
            String sourceKey = (item.get("sourceKey") == null || String.valueOf(item.get("sourceKey")).isBlank())
                    ? code : String.valueOf(item.get("sourceKey"));
            String idKey = type + "|" + batchScope + "|" + sourceKey;
            String identityId = identityIds.get(idKey);
            if (identityId != null) {
                identityUpdateMap.put(identityId, new Object[] {assetId, batch.id(), actor.id(), ts, identityId});
            } else {
                identityInsertMap.put(idKey, new Object[] {UUID.randomUUID().toString(), org, batch.sourceSet(), type, batchScope,
                        sourceKey, code, assetId, batch.id(), actor.id(), ts, ts});
            }
        }
        identityInserts.addAll(identityInsertMap.values());
        identityUpdates.addAll(identityUpdateMap.values());
        batchUpdate("""
                INSERT INTO eam_asset (id, org_id, domain, asset_type, code, current_version) VALUES (?, ?, 'BUSINESS', ?, ?, ?)
                """, assetInserts);
        batchUpdate("UPDATE eam_asset SET current_version = ? WHERE org_id = ? AND id = ?", assetUpdates);
        batchUpdate("""
                INSERT INTO eam_asset_version (org_id, asset_id, version_number, asset_name, status, attributes_json, created_at)
                VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?)
                """, versionInserts);
        batchUpdate("""
                INSERT INTO eam_source_identity (id, org_id, source_set, asset_type, scope_key, source_key, source_value,
                    target_id, batch_id, origin, confirmed_by, confirmed_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'IMPORT', ?, ?, ?)
                """, identityInserts);
        batchUpdate("""
                UPDATE eam_source_identity SET target_id = ?, batch_id = ?, confirmed_by = ?, confirmed_at = ? WHERE id = ?
                """, identityUpdates);

        Map<String, String> batchItemAsset = new HashMap<>();
        Map<String, String> batchItemState = new HashMap<>();
        jdbc.query("SELECT id, asset_id, state FROM eam_batch_item WHERE org_id = ? AND batch_id = ?",
                rs -> { batchItemAsset.put(rs.getString("id"), rs.getString("asset_id")); batchItemState.put(rs.getString("id"), rs.getString("state")); },
                org, batch.id());
        var linkRows = new ArrayList<Object[]>();
        var seenRelations = new HashSet<String>();
        for (Map<String, Object> link : links) {
            String sourceItemId = String.valueOf(link.get("sourceItemId"));
            String sourceAssetId = itemAssetIds.get(sourceItemId);
            if (sourceAssetId == null) continue;
            Integer sourceVersion = publishedVersion.get(sourceAssetId);
            if (sourceVersion == null) continue;
            String targetItemId = link.get("targetItemId") == null ? null : String.valueOf(link.get("targetItemId"));
            String targetId = link.get("targetId") == null ? null : String.valueOf(link.get("targetId"));
            if (targetItemId != null) {
                targetId = itemAssetIds.get(targetItemId);
                if (targetId == null) {
                    String state = batchItemState.get(targetItemId);
                    if ("SKIPPED".equals(state) || "BLOCKED".equals(state)) continue;
                    targetId = batchItemAsset.get(targetItemId);
                }
            }
            if (targetId == null) continue;
            String relationKey = String.valueOf(link.get("relationKey"));
            String relationType = String.valueOf(link.get("relationType"));
            String uniqueKey = sourceAssetId + "|" + sourceVersion + "|" + relationKey + "|" + targetId + "|" + relationType;
            if (!seenRelations.add(uniqueKey)) continue;
            linkRows.add(new Object[] {UUID.randomUUID().toString(), org, sourceAssetId, sourceVersion, targetId, relationType,
                    relationKey, link.get("sourceRelationId") == null ? null : String.valueOf(link.get("sourceRelationId")),
                    link.get("relationName") == null ? null : String.valueOf(link.get("relationName")),
                    link.get("rawType") == null ? null : String.valueOf(link.get("rawType")),
                    link.get("metadata") == null ? null : data.encode(link.get("metadata"))});
        }
        batchUpdate("""
                INSERT INTO eam_relation_version (id, org_id, source_id, source_version, target_id, relation_type,
                    relation_key, source_relation_id, relation_name, raw_type, metadata_json)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, linkRows);

        String baseline = UUID.randomUUID().toString();
        int sequence = currentBaseline == null ? 1 : 1 + (jdbc.queryForObject(
                "SELECT sequence_number FROM eam_baseline WHERE org_id = ? AND id = ?", Integer.class, org, currentBaseline));
        jdbc.update("INSERT INTO eam_baseline (id, org_id, sequence_number, previous_id, created_at) VALUES (?, ?, ?, ?, ?)",
                baseline, org, sequence, currentBaseline, ts);
        if (currentBaseline != null) {
            jdbc.update("""
                    INSERT INTO eam_baseline_member (org_id, baseline_id, asset_id, version_number)
                    SELECT org_id, ?, asset_id, version_number FROM eam_baseline_member
                    WHERE org_id = ? AND baseline_id = ?
                      AND NOT EXISTS (
                        SELECT 1 FROM eam_baseline_member dup
                        WHERE dup.org_id = eam_baseline_member.org_id AND dup.baseline_id = ? AND dup.asset_id = eam_baseline_member.asset_id
                      )
                    """, baseline, org, currentBaseline, baseline);
            jdbc.update("""
                    INSERT INTO eam_er_baseline_member (org_id, baseline_id, object_kind, object_id, version_no)
                    SELECT org_id, ?, object_kind, object_id, version_no FROM eam_er_baseline_member
                    WHERE org_id = ? AND baseline_id = ?
                    """, baseline, org, currentBaseline);
        }
        var memberRows = new ArrayList<Object[]>();
        for (var entry : publishedVersion.entrySet()) {
            memberRows.add(new Object[] {org, baseline, entry.getKey(), entry.getValue()});
        }
        // Existing assets keep their identity but use the newly published version in this baseline.
        for (var entry : publishedVersion.entrySet()) {
            jdbc.update("DELETE FROM eam_baseline_member WHERE org_id = ? AND baseline_id = ? AND asset_id = ?", org, baseline, entry.getKey());
        }
        batchUpdate("INSERT INTO eam_baseline_member (org_id, baseline_id, asset_id, version_number) VALUES (?, ?, ?, ?)", memberRows);
        jdbc.update("UPDATE eam_org_scope SET current_baseline_id = ? WHERE org_id = ?", baseline, org);
        jdbc.update("UPDATE eam_import_batch SET state = 'PUBLISHED', phase = 'RELEASE', published_baseline_id = ?, revision = revision + 1, updated_at = ? WHERE id = ?",
                baseline, ts, batch.id());
        jdbc.update("UPDATE eam_batch_submission SET state = 'PUBLISHED' WHERE org_id = ? AND batch_id = ? AND round_number = ?",
                org, batch.id(), ((Number) submission.get("round_number")).intValue());
        Set<String> models = new LinkedHashSet<>();
        for (Map<String, Object> item : items) models.add(String.valueOf(item.get("type")));
        for (String model : models) {
            jdbc.update("""
                    INSERT INTO eam_model_release (id, org_id, batch_id, baseline_id, model_key, scope_key, package_version, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """, UUID.randomUUID().toString(), org, batch.id(), baseline, model, batch.scopeKey(),
                    batch.packageVersion(), ts);
        }
        data.audit(actor, "IMPORT_PUBLISHED", "BASELINE", baseline, Map.of("batchId", batch.id(), "items", itemAssetIds.size(),
                "links", linkRows.size(), "sequence", sequence));
        data.outbox(org, "ImportPublished", batch.id(), 1, Map.of("batchId", batch.id(), "baselineId", baseline));
    }

    private void batchUpdate(String sql, List<Object[]> rows) {
        for (int offset = 0; offset < rows.size(); offset += 500) {
            jdbc.batchUpdate(sql, rows.subList(offset, Math.min(rows.size(), offset + 500)));
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseJsonMap(String json) {
        try {
            return data.json.readValue(json, Map.class);
        } catch (Exception ex) {
            throw new IllegalStateException("Invalid snapshot json", ex);
        }
    }

    record Download(String fileName, Path path) {}

    Download downloadFile(CurrentUser actor, String batchId, String fileId) {
        BatchRow batch = batch(actor.orgId(), batchId);
        requireBatchAccess(actor, batch);
        var rows = jdbc.queryForList("SELECT file_name, storage_key FROM eam_source_file WHERE org_id = ? AND batch_id = ? AND id = ?",
                batch.orgId(), batch.id(), fileId);
        if (rows.isEmpty()) throw error(NOT_FOUND, "源文件不存在");
        Path path = root.resolve(String.valueOf(rows.get(0).get("storage_key"))).normalize();
        if (!path.startsWith(root) || !Files.exists(path)) throw error(NOT_FOUND, "源文件不可用");
        return new Download(String.valueOf(rows.get(0).get("file_name")), path);
    }

    List<Map<String, Object>> slides(CurrentUser actor, String batchId, String fileId) {
        BatchRow batch = batch(actor.orgId(), batchId);
        requireBatchAccess(actor, batch);
        return collection(actor, batchId, "slides", Map.of("fileId", fileId));
    }
}
