package com.eam.core;

import static com.eam.core.CoreData.now;

import com.eam.core.CoreData.Asset;
import com.eam.security.Access.CurrentUser;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.xml.parsers.DocumentBuilderFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

@Service
class ProcessDiagramService {
    private static final Pattern SLIDE = Pattern.compile("ppt/slides/slide(\\d+)\\.xml");
    private static final double EMU_PER_PX = 9525.0;
    private final CoreData data;
    private final JdbcTemplate jdbc;
    private final List<Path> roots;

    ProcessDiagramService(CoreData data, @Value("${eam.import-dir:}") String directory) {
        this.data = data;
        this.jdbc = data.jdbc;
        this.roots = candidateRoots(directory);
    }

    private static List<Path> candidateRoots(String configured) {
        List<Path> result = new ArrayList<>();
        if (configured != null && !configured.isBlank()) addPath(result, Path.of(configured));
        addPath(result, Path.of("./data/imports"));
        addPath(result, Path.of(System.getProperty("java.io.tmpdir"), "eam-imports"));
        return result;
    }

    private static void addPath(List<Path> list, Path path) {
        Path absolute = path.toAbsolutePath().normalize();
        if (!list.contains(absolute)) list.add(absolute);
    }

    private Path findStoredFile(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) return null;
        for (Path root : roots) {
            Path candidate = root.resolve(storageKey).normalize();
            if (candidate.startsWith(root) && Files.isRegularFile(candidate)) return candidate;
        }
        return null;
    }

    record RawShape(String id, String shape, String text, double x, double y, double w, double h,
                    double fontSize, boolean bold, String fill, String stroke, String dash,
                    String stId, String enId, Integer stIdx, Integer enIdx, boolean arrowStart, boolean arrowEnd,
                    double rotation, boolean flipH, boolean flipV) {}

    record FlowResult(String title, Map<String, Object> flow, int nodeCount, int edgeCount) {}

    @Transactional
    public Map<String, Object> rebuild(CurrentUser actor) {
        String org = actor.orgId();
        String baseline = data.baseline(org, false);
        List<Asset> assets = baseline == null ? List.of() : data.assets(org, baseline, "BUSINESS");
        Map<String, List<Asset>> processByName = new HashMap<>();
        for (Asset asset : assets) {
            if (!"PROCESS".equals(asset.type())) continue;
            processByName.computeIfAbsent(processKey(asset.name()), key -> new ArrayList<>()).add(asset);
        }
        List<Map<String, Object>> files = jdbc.queryForList("""
                SELECT id, relative_path, file_name, storage_key, topic FROM eam_source_file
                WHERE org_id = ? AND media_kind = 'pptx' AND LOWER(file_name) LIKE '%2.11%'
                ORDER BY relative_path, id
                """, org);
        // Rebuilding imported evidence must keep stable ids so active manual replacements
        // and the source/version audit trail remain linked to the same imported page.
        Map<String, String> previousIds = new HashMap<>();
        jdbc.query("SELECT id, source_file_id, slide_no FROM eam_process_diagram WHERE org_id = ?", rs -> {
            previousIds.put(rs.getString(2) + "|" + rs.getInt(3), rs.getString(1));
        }, org);
        int fileCount = 0, missingFiles = 0, parsedSlides = 0, stored = 0, matched = 0, unmatched = 0, noFlow = 0, failedSlides = 0;
        var rows = new ArrayList<Object[]>();
        OffsetDateTime ts = now();
        for (Map<String, Object> file : files) {
            Path path = findStoredFile(String.valueOf(file.get("storage_key")));
            if (path == null) { missingFiles++; continue; }
            fileCount++;
            String topic = file.get("topic") == null ? "" : String.valueOf(file.get("topic"));
            try {
                List<FlowResult> flows = extractFile(Files.readAllBytes(path));
                int slideNo = 0;
                for (FlowResult result : flows) {
                    slideNo++;
                    if (result.flow() == null) continue;
                    if (result.nodeCount() < 2 || result.edgeCount() < 1) { noFlow++; continue; }
                    parsedSlides++;
                    Asset target = matchAsset(result, topic, processByName);
                    if (target != null) matched++; else unmatched++;
                    Map<String, Object> flow = new LinkedHashMap<>(result.flow());
                    flow.put("sourceFileName", file.get("file_name"));
                    flow.put("sourcePath", file.get("relative_path"));
                    flow.put("topic", topic);
                    Map<String, Object> bpmn = toBpmn(flow);
                    String stableId = previousIds.getOrDefault(file.get("id") + "|" + slideNo, UUID.randomUUID().toString());
                    rows.add(new Object[] {stableId, org, target == null ? null : target.id(), topic,
                            truncate(result.title(), 390), file.get("id"), truncate(String.valueOf(file.get("file_name")), 390),
                            file.get("relative_path"), slideNo, "ACTIVITY_TASK_CHART",
                            ((Number) flow.getOrDefault("width", 1280)).doubleValue(),
                            ((Number) flow.getOrDefault("height", 720)).doubleValue(),
                            data.encode(flow), data.encode(bpmn), ts, ts});
                }
            } catch (Exception ex) {
                failedSlides++;
            }
        }
        if (missingFiles > 0 && files.size() == missingFiles) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "未找到最初导入的流程PPT原件，请确认导入文件存储目录可用");
        }
        jdbc.update("DELETE FROM eam_process_diagram WHERE org_id = ?", org);
        String sql = """
                INSERT INTO eam_process_diagram (id, org_id, asset_id, topic, title, source_file_id, source_file_name,
                    relative_path, slide_no, page_kind, width, height, flow_json, bpmn_json, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        for (int offset = 0; offset < rows.size(); offset += 100) jdbc.batchUpdate(sql, rows.subList(offset, Math.min(rows.size(), offset + 100)));
        for (Object[] row : rows) stored++;
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("sourceFiles", files.size());
        stats.put("processedFiles", fileCount);
        stats.put("missingFiles", missingFiles);
        stats.put("flows", stored);
        stats.put("matchedFlows", matched);
        stats.put("unmatchedFlows", unmatched);
        stats.put("skippedNoFlow", noFlow);
        stats.put("failedFiles", failedSlides);
        stats.put("processAssets", assets.stream().filter(asset -> "PROCESS".equals(asset.type())).count());
        stats.put("generatedAt", ts);
        data.audit(actor, "PROCESS_DIAGRAM_REBUILT", "PROCESS_DIAGRAM", org, stats);
        return stats;
    }

    List<Map<String, Object>> diagrams(CurrentUser actor, String assetId) {
        String org = actor.orgId();
        return jdbc.query("""
                SELECT id, asset_id, topic, title, source_file_id, source_file_name, relative_path, slide_no,
                    page_kind, width, height, flow_json, bpmn_json, updated_at
                FROM eam_process_diagram WHERE org_id = ? AND asset_id = ?
                ORDER BY source_file_name, slide_no, id
                """, (rs, row) -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", rs.getString("id"));
            item.put("assetId", rs.getString("asset_id"));
            item.put("topic", rs.getString("topic"));
            item.put("title", rs.getString("title"));
            item.put("sourceFileId", rs.getString("source_file_id"));
            item.put("sourceFileName", rs.getString("source_file_name"));
            item.put("relativePath", rs.getString("relative_path"));
            item.put("slideNo", rs.getInt("slide_no"));
            item.put("pageKind", rs.getString("page_kind"));
            item.put("width", rs.getDouble("width"));
            item.put("height", rs.getDouble("height"));
            item.put("updatedAt", rs.getObject("updated_at", OffsetDateTime.class));
            Map<String, Object> flow = data.decode(rs.getString("flow_json"), Map.class);
            String bpmnJson = rs.getString("bpmn_json");
            item.put("flow", flow);
            item.put("bpmn", bpmnJson == null || bpmnJson.isBlank() ? toBpmn(flow) : data.decode(bpmnJson, Map.class));
            return item;
        }, org, assetId);
    }

    List<Map<String, Object>> summary(CurrentUser actor) {
        return jdbc.query("""
                SELECT source_file_name, topic, COUNT(*) AS diagram_count, COUNT(DISTINCT asset_id) AS asset_count
                FROM eam_process_diagram WHERE org_id = ? GROUP BY source_file_name, topic ORDER BY topic, source_file_name
                """, (rs, row) -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("sourceFileName", rs.getString("source_file_name"));
            item.put("topic", rs.getString("topic"));
            item.put("diagramCount", rs.getInt("diagram_count"));
            item.put("assetCount", rs.getInt("asset_count"));
            return item;
        }, actor.orgId());
    }

    private Asset matchAsset(FlowResult result, String topic, Map<String, List<Asset>> processByName) {
        List<Asset> direct = matchByName(result.title(), processByName);
        if (!direct.isEmpty()) return pick(direct, topic);
        // Try the text of the largest shapes if the title heuristic was not an asset name.
        List<String> texts = new ArrayList<>();
        if (result.flow() != null) {
            for (Object raw : (List<?>) result.flow().getOrDefault("nodes", List.of())) {
                if (raw instanceof Map<?, ?> map && map.get("name") != null) texts.add(String.valueOf(map.get("name")));
            }
            for (Object raw : (List<?>) result.flow().getOrDefault("annotations", List.of())) {
                if (raw instanceof Map<?, ?> map && map.get("text") != null) texts.add(String.valueOf(map.get("text")));
            }
        }
        texts.sort(Comparator.comparingInt(String::length).reversed());
        for (String text : texts) {
            List<Asset> found = matchByName(text, processByName);
            if (!found.isEmpty()) return pick(found, topic);
        }
        return null;
    }

    private List<Asset> matchByName(String text, Map<String, List<Asset>> processByName) {
        if (text == null || text.isBlank()) return List.of();
        for (String variant : titleVariants(text)) {
            List<Asset> found = processByName.get(variant);
            if (found != null && !found.isEmpty()) return found;
        }
        return List.of();
    }

    private Asset pick(List<Asset> matches, String topic) {
        String normalizedTopic = normalize(topic);
        for (Asset asset : matches) {
            JsonNode attrs = asset.attributes();
            String assetTopic = attrs == null ? "" : attrs.path("topic").asText(attrs.path("domainName").asText(""));
            String t = normalize(assetTopic);
            if (!normalizedTopic.isBlank() && !t.isBlank() && (normalizedTopic.contains(t) || t.contains(normalizedTopic))) return asset;
            String name = asset.name();
            if (name.contains("香港") && topic.contains("香港")) return asset;
        }
        return matches.stream().sorted(Comparator.comparing(Asset::code)).findFirst().orElse(matches.get(0));
    }

    private static List<String> titleVariants(String text) {
        LinkedHashSet<String> variants = new LinkedHashSet<>();
        String clean = text == null ? "" : text.strip();
        variants.add(normalize(clean));
        variants.add(normalize(clean.replaceAll("[（(][^（）()]{0,30}[）)]\\s*$", "")));
        // Some PPT titles wrap a word with spaces such as "非融资 性 保函".
        variants.remove("");
        return new ArrayList<>(variants);
    }

    private static String processKey(String text) { return normalize(text); }

    private static String normalize(String text) {
        if (text == null) return "";
        String value = text.replace('（', '(').replace('）', ')').replaceAll("[\\s\\u00a0]+", "");
        value = value.replaceAll("^[①②③④⑤⑥⑦⑧⑨⑩0-9一二三四五六七八九十.、)）\\-－_]+", "");
        return value.strip();
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    private List<FlowResult> extractFile(byte[] bytes) throws Exception {
        File temp = File.createTempFile("eam-process-ptt-", ".pptx");
        try {
            Files.write(temp.toPath(), bytes);
            try (ZipFile zip = new ZipFile(temp)) {
                double slideWidth = 1280, slideHeight = 720;
                ZipEntry presentation = zip.getEntry("ppt/presentation.xml");
                if (presentation != null) {
                    Document pres = xml(zip.getInputStream(presentation).readAllBytes());
                    Element size = firstByLocal(pres.getDocumentElement(), "sldSz");
                    if (size != null) {
                        double cx = numberAttr(size, "cx"), cy = numberAttr(size, "cy");
                        if (cx > 0 && cy > 0) { slideWidth = cx / EMU_PER_PX; slideHeight = cy / EMU_PER_PX; }
                    }
                }
                List<Map.Entry<Integer, String>> slides = new ArrayList<>();
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    Matcher matcher = SLIDE.matcher(entry.getName());
                    if (matcher.matches()) slides.add(Map.entry(Integer.parseInt(matcher.group(1)), entry.getName()));
                }
                slides.sort(Map.Entry.comparingByKey());
                List<FlowResult> result = new ArrayList<>();
                for (var slide : slides) {
                    try {
                        Document doc = xml(zip.getInputStream(zip.getEntry(slide.getValue())).readAllBytes());
                        Element tree = firstByLocal(doc.getDocumentElement(), "spTree");
                        if (tree == null) { result.add(new FlowResult("", null, 0, 0)); continue; }
                        List<RawShape> shapes = new ArrayList<>();
                        List<RawShape> connectors = new ArrayList<>();
                        collect(tree, 0, 0, 1, 1, shapes, connectors);
                        result.add(buildFlow(shapes, connectors, slideWidth, slideHeight));
                    } catch (Exception ex) {
                        result.add(new FlowResult("", null, 0, 0));
                    }
                }
                return result;
            }
        } finally {
            temp.delete();
        }
    }

    private static Document xml(byte[] bytes) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
    }

    private void collect(Element parent, double ox, double oy, double sx, double sy, List<RawShape> shapes, List<RawShape> connectors) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (!(node instanceof Element element)) continue;
            String tag = element.getLocalName();
            if ("grpSp".equals(tag)) {
                Element xfrm = childElement(childElement(element, "grpSpPr"), "xfrm");
                String text = extractText(element);
                boolean hasConnector = firstByLocal(element, "cxnSp") != null;
                if (xfrm != null && !text.isBlank() && !hasConnector) {
                    double[] box = boxFromXfrm(xfrm, ox, oy, sx, sy);
                    if (box != null) {
                        shapes.add(new RawShape(shapeId(element), "group", text, box[0], box[1], box[2], box[3],
                                maxFontSize(element), isBold(element), colorOf(childElement(element, "grpSpPr"), true),
                                colorOf(childElement(element, "grpSpPr"), false), null, null, null, null, null, false, false, 0, false, false));
                    }
                } else if (xfrm != null) {
                    Element off = childElement(xfrm, "off"), ext = childElement(xfrm, "ext"),
                            chOff = childElement(xfrm, "chOff"), chExt = childElement(xfrm, "chExt");
                    double nsx = 1, nsy = 1, nox = 0, noy = 0;
                    if (off != null && ext != null && chOff != null && chExt != null && numberAttr(chExt, "cx") != 0 && numberAttr(chExt, "cy") != 0) {
                        double gx = numberAttr(off, "x"), gy = numberAttr(off, "y");
                        double gex = numberAttr(ext, "cx"), gey = numberAttr(ext, "cy");
                        double cox = numberAttr(chOff, "x"), coy = numberAttr(chOff, "y");
                        double cex = numberAttr(chExt, "cx"), cey = numberAttr(chExt, "cy");
                        nsx = gex / cex; nsy = gey / cey;
                        nox = ox + (gx - cox * nsx) * sx;
                        noy = oy + (gy - coy * nsy) * sy;
                    }
                    collect(element, nox, noy, sx * nsx, sy * nsy, shapes, connectors);
                } else {
                    collect(element, ox, oy, sx, sy, shapes, connectors);
                }
            } else if ("sp".equals(tag)) {
                Element spPr = childElement(element, "spPr");
                Element xfrm = childElement(spPr, "xfrm");
                if (xfrm == null) continue;
                double[] box = boxFromXfrm(xfrm, ox, oy, sx, sy);
                if (box == null) continue;
                Element geom = childElement(spPr, "prstGeom");
                String shape = geom == null ? "" : geom.getAttribute("prst");
                String fill = colorOf(spPr, true);
                String stroke = colorOf(spPr, false);
                String dash = dashOf(spPr);
                shapes.add(new RawShape(shapeId(element), shape, extractText(element), box[0], box[1], box[2], box[3],
                        maxFontSize(element), isBold(element), fill, stroke, dash, null, null, null, null, false, false, 0, false, false));
            } else if ("cxnSp".equals(tag)) {
                Element st = firstByLocal(element, "stCxn");
                Element en = firstByLocal(element, "endCxn");
                String stId = st == null ? null : st.getAttribute("id");
                String enId = en == null ? null : en.getAttribute("id");
                Integer stIdx = st == null || st.getAttribute("idx").isBlank() ? null : parseInt(st.getAttribute("idx"));
                Integer enIdx = en == null || en.getAttribute("idx").isBlank() ? null : parseInt(en.getAttribute("idx"));
                Element head = firstByLocal(element, "headEnd");
                Element tail = firstByLocal(element, "tailEnd");
                boolean arrowStart = head != null && !"none".equalsIgnoreCase(head.getAttribute("type"));
                boolean arrowEnd = tail == null || !"none".equalsIgnoreCase(tail.getAttribute("type"));
                Element spPr = childElement(element, "spPr");
                Element geom = childElement(spPr, "prstGeom");
                String prst = geom == null ? "" : geom.getAttribute("prst");
                Element xfrm = childElement(spPr, "xfrm");
                double[] box = boxFromXfrm(xfrm, ox, oy, sx, sy);
                double rotation = xfrm == null ? 0 : numberAttr(xfrm, "rot") / 60000.0;
                boolean flipH = xfrm != null && ("1".equals(xfrm.getAttribute("flipH")) || "true".equalsIgnoreCase(xfrm.getAttribute("flipH")));
                boolean flipV = xfrm != null && ("1".equals(xfrm.getAttribute("flipV")) || "true".equalsIgnoreCase(xfrm.getAttribute("flipV")));
                connectors.add(new RawShape(shapeId(element), prst, "", box == null ? 0 : box[0], box == null ? 0 : box[1],
                        box == null ? 0 : box[2], box == null ? 0 : box[3], 10, false, null, null, dashOf(spPr),
                        stId, enId, stIdx, enIdx, arrowStart, arrowEnd, rotation, flipH, flipV));
            }
        }
    }

    private static double[] boxFromXfrm(Element xfrm, double ox, double oy, double sx, double sy) {
        Element off = childElement(xfrm, "off"), ext = childElement(xfrm, "ext");
        if (off == null || ext == null) return null;
        double x = ox + numberAttr(off, "x") * sx, y = oy + numberAttr(off, "y") * sy;
        double w = numberAttr(ext, "cx") * sx, h = numberAttr(ext, "cy") * sy;
        return new double[] {x / EMU_PER_PX, y / EMU_PER_PX, w / EMU_PER_PX, h / EMU_PER_PX};
    }

    private static String shapeId(Element element) {
        Element cNvPr = firstByLocal(element, "cNvPr");
        return cNvPr == null ? "" : cNvPr.getAttribute("id");
    }

    private static String extractText(Element element) {
        List<String> paragraphs = new ArrayList<>();
        NodeList bodies = element.getElementsByTagNameNS("*", "txBody");
        if (bodies.getLength() == 0) return "";
        NodeList children = ((Element) bodies.item(0)).getElementsByTagNameNS("*", "p");
        for (int i = 0; i < children.getLength(); i++) {
            Element paragraph = (Element) children.item(i);
            StringBuilder text = new StringBuilder();
            NodeList runs = paragraph.getElementsByTagNameNS("*", "t");
            for (int j = 0; j < runs.getLength(); j++) {
                String value = runs.item(j).getTextContent();
                if (value != null) text.append(value);
            }
            String clean = text.toString().strip();
            if (!clean.isBlank()) paragraphs.add(clean);
        }
        return String.join("\n", paragraphs).strip();
    }

    private static double maxFontSize(Element element) {
        double max = 0;
        NodeList nodes = element.getElementsByTagNameNS("*", "rPr");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element el = (Element) nodes.item(i);
            String sz = el.getAttribute("sz");
            if (!sz.isBlank()) { try { max = Math.max(max, Integer.parseInt(sz) / 100.0); } catch (NumberFormatException ignored) {} }
        }
        NodeList ends = element.getElementsByTagNameNS("*", "endParaRPr");
        for (int i = 0; i < ends.getLength(); i++) {
            Element el = (Element) ends.item(i);
            String sz = el.getAttribute("sz");
            if (!sz.isBlank()) { try { max = Math.max(max, Integer.parseInt(sz) / 100.0); } catch (NumberFormatException ignored) {} }
        }
        return max > 0 ? max : 11;
    }

    private static boolean isBold(Element element) {
        NodeList nodes = element.getElementsByTagNameNS("*", "rPr");
        for (int i = 0; i < nodes.getLength(); i++) {
            String b = ((Element) nodes.item(i)).getAttribute("b");
            if ("1".equals(b) || "true".equalsIgnoreCase(b)) return true;
        }
        return false;
    }

    private static String colorOf(Element container, boolean fill) {
        if (container == null) return null;
        Element holder = fill ? childElement(container, "solidFill") : childElement(childElement(container, "ln"), "solidFill");
        if (holder == null) return null;
        Element srgb = firstByLocal(holder, "srgbClr");
        if (srgb != null && !srgb.getAttribute("val").isBlank()) return "#" + srgb.getAttribute("val");
        Element scheme = firstByLocal(holder, "schemeClr");
        if (scheme != null) {
            return switch (scheme.getAttribute("val")) {
                case "bg1" -> "#FFFFFF";
                case "tx1" -> "#222222";
                case "accent1" -> "#F58220";
                case "accent2" -> "#4B7BB5";
                default -> null;
            };
        }
        return null;
    }

    private static String dashOf(Element spPr) {
        Element ln = childElement(spPr, "ln");
        Element dash = childElement(ln, "prstDash");
        return dash == null ? null : dash.getAttribute("val");
    }

    private static Element childElement(Element parent, String localName) {
        if (parent == null) return null;
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element element && localName.equals(element.getLocalName())) return element;
        }
        return null;
    }

    private static Element firstByLocal(Element root, String localName) {
        if (root == null) return null;
        if (localName.equals(root.getLocalName())) return root;
        NodeList children = root.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element element) {
                Element found = firstByLocal(element, localName);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static double numberAttr(Element element, String attr) {
        if (element == null) return 0;
        try { return Double.parseDouble(element.getAttribute(attr)); } catch (Exception ex) { return 0; }
    }

    private static Integer parseInt(String value) {
        try { return Integer.parseInt(value.strip()); } catch (Exception ex) { return null; }
    }

    private FlowResult buildFlow(List<RawShape> shapes, List<RawShape> connectors, double width, double height) {
        Set<String> referenced = new HashSet<>();
        for (RawShape connector : connectors) {
            if (connector.stId() != null && !connector.stId().isBlank()) referenced.add(connector.stId());
            if (connector.enId() != null && !connector.enId().isBlank()) referenced.add(connector.enId());
        }
        Map<String, RawShape> shapeById = new LinkedHashMap<>();
        for (RawShape shape : shapes) if (shape.id() != null && !shape.id().isBlank()) shapeById.putIfAbsent(shape.id(), shape);

        List<RawShape> lanesRaw = new ArrayList<>();
        for (RawShape shape : shapes) {
            if (shape.id().isBlank() || referenced.contains(shape.id())) continue;
            String norm = normalize(shape.text());
            if (norm.isBlank() || isGenericText(norm)) continue;
            if (shape.x() <= width * 0.08 && shape.x() + shape.w() <= width * 0.22 && shape.w() >= 45 && shape.w() <= width * 0.18 && shape.h() >= 16 && norm.length() <= 40) {
                lanesRaw.add(shape);
            }
        }
        lanesRaw.sort(Comparator.comparingDouble(RawShape::y).thenComparingDouble(RawShape::x));
        Set<String> laneIds = new HashSet<>();
        List<Map<String, Object>> lanes = new ArrayList<>();
        for (int i = 0; i < lanesRaw.size(); i++) {
            RawShape lane = lanesRaw.get(i);
            laneIds.add(lane.id());
            double end = i + 1 < lanesRaw.size() ? lanesRaw.get(i + 1).y() : height;
            double laneHeight = Math.max(lane.h(), end - lane.y());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", "lane-" + safeId(lane.id()));
            item.put("name", cleanSingleLine(lane.text()));
            item.put("x", round(lane.x()));
            item.put("y", round(lane.y()));
            item.put("w", round(Math.max(lane.w(), width - lane.x() - 4)));
            item.put("h", round(Math.min(laneHeight, height - lane.y())));
            item.put("labelX", round(lane.x()));
            item.put("labelW", round(lane.w()));
            lanes.add(item);
        }

        List<RawShape> textCandidates = new ArrayList<>();
        for (RawShape shape : shapes) {
            if (shape.id().isBlank() || referenced.contains(shape.id()) || laneIds.contains(shape.id())) continue;
            String norm = normalize(shape.text());
            if (norm.isBlank() || isGenericText(norm) || Set.of("是", "否").contains(norm)) continue;
            textCandidates.add(shape);
        }
        textCandidates.sort(Comparator.comparingDouble(RawShape::fontSize).reversed()
                .thenComparingDouble(RawShape::y).thenComparing(Comparator.comparingInt((RawShape s) -> s.text().length()).reversed()));
        RawShape titleShape = textCandidates.isEmpty() ? null : textCandidates.get(0);
        String title = titleShape == null ? "" : cleanSingleLine(titleShape.text());
        Set<String> consumed = new HashSet<>(laneIds);
        if (titleShape != null) consumed.add(titleShape.id());

        List<RawShape> nodeShapes = new ArrayList<>();
        for (RawShape shape : shapes) {
            if (shape.id().isBlank() || !referenced.contains(shape.id())) continue;
            if (nodeShapes.stream().noneMatch(existing -> existing.id().equals(shape.id()))) nodeShapes.add(shape);
        }
        nodeShapes.sort(Comparator.comparingDouble(RawShape::y).thenComparingDouble(RawShape::x));

        List<RawShape> unusedTexts = new ArrayList<>();
        for (RawShape shape : shapes) {
            if (shape.id().isBlank() || referenced.contains(shape.id()) || consumed.contains(shape.id())) continue;
            String norm = normalize(shape.text());
            if (norm.isBlank() || isGenericText(norm)) continue;
            unusedTexts.add(shape);
        }
        Map<String, Object> labelOwner = new LinkedHashMap<>();
        Map<String, String> resolvedLabels = new HashMap<>();
        for (RawShape node : nodeShapes) {
            String label = cleanText(node.text());
            if (label.isBlank()) {
                RawShape nearest = null;
                double best = Double.MAX_VALUE;
                for (RawShape candidate : unusedTexts) {
                    if (consumed.contains(candidate.id())) continue;
                    double d = boxDistance(node, candidate);
                    if (d < best && d <= Math.max(120, node.w() * 0.9)) { best = d; nearest = candidate; }
                }
                if (nearest != null) {
                    label = cleanSingleLine(nearest.text());
                    consumed.add(nearest.id());
                }
            }
            if (label.isBlank()) label = "事件";
            resolvedLabels.put(node.id(), label);
        }

        List<Map<String, Object>> nodes = new ArrayList<>();
        Map<String, String> rawIdToNodeId = new LinkedHashMap<>();
        Map<String, String> nodeTypes = new LinkedHashMap<>();
        for (RawShape raw : nodeShapes) {
            String nodeId = "n-" + safeId(raw.id());
            rawIdToNodeId.put(raw.id(), nodeId);
            String label = resolvedLabels.getOrDefault(raw.id(), "事件");
            String shape = raw.shape() == null ? "" : raw.shape().toLowerCase(Locale.ROOT);
            String type;
            if (shape.contains("diamond") || shape.contains("decision")) type = "gateway";
            else if (shape.contains("ellipse") || shape.contains("oval")) {
                type = label.contains("结束") || label.contains("终点") ? "end" : label.contains("开始") || label.contains("起点") ? "start" : "event";
            } else type = "task";
            nodeTypes.put(nodeId, type);
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("id", nodeId);
            node.put("rawId", raw.id());
            node.put("type", type);
            node.put("name", label);
            node.put("x", round(raw.x()));
            node.put("y", round(raw.y()));
            node.put("w", round(Math.max(raw.w(), 24)));
            node.put("h", round(Math.max(raw.h(), 20)));
            node.put("shape", raw.shape());
            node.put("fill", raw.fill());
            node.put("stroke", raw.stroke());
            node.put("fontSize", round(raw.fontSize()));
            node.put("bold", raw.bold());
            String laneId = laneFor(lanes, raw.x() + raw.w() / 2, raw.y() + raw.h() / 2);
            if (laneId != null) node.put("laneId", laneId);
            nodes.add(node);
        }

        List<Map<String, Object>> edges = new ArrayList<>();
        Map<String, Integer> inDegree = new HashMap<>(), outDegree = new HashMap<>();
        int edgeNo = 0;
        for (RawShape connector : connectors) {
            String stId = connector.stId(), enId = connector.enId();
            if ((stId == null || stId.isBlank() || enId == null || enId.isBlank()) && connector.w() <= 220 && connector.h() <= 220) {
                String[] inferred = inferEndpoints(connector, shapes, referenced);
                if (stId == null || stId.isBlank()) stId = inferred[0];
                if (enId == null || enId.isBlank()) enId = inferred[1];
            }
            if (stId == null || enId == null) continue;
            String from = rawIdToNodeId.get(stId), to = rawIdToNodeId.get(enId);
            if (from == null || to == null || from.equals(to)) continue;
            Map<String, Object> edge = new LinkedHashMap<>();
            edgeNo++;
            edge.put("id", "e-" + (connector.id().isBlank() ? edgeNo : safeId(connector.id())));
            edge.put("from", from);
            edge.put("to", to);
            if (connector.stIdx() != null) edge.put("fromSide", connector.stIdx());
            if (connector.enIdx() != null) edge.put("toSide", connector.enIdx());
            edge.put("arrowStart", connector.arrowStart());
            edge.put("arrowEnd", connector.arrowEnd());
            edge.put("type", connector.shape());
            edges.add(edge);
            inDegree.merge(to, 1, Integer::sum);
            outDegree.merge(from, 1, Integer::sum);
        }
        for (Map<String, Object> node : nodes) {
            String type = String.valueOf(node.get("type"));
            if (!"event".equals(type)) continue;
            String id = String.valueOf(node.get("id"));
            if (inDegree.getOrDefault(id, 0) == 0) node.put("type", "start");
            else if (outDegree.getOrDefault(id, 0) == 0) node.put("type", "end");
        }

        List<Map<String, Object>> annotations = new ArrayList<>();
        for (RawShape shape : shapes) {
            if (shape.id().isBlank() || referenced.contains(shape.id()) || consumed.contains(shape.id()) || laneIds.contains(shape.id())) continue;
            String text = cleanText(shape.text());
            if (text.isBlank() || normalize(text).length() > 120) continue;
            if (isGenericText(normalize(text))) continue;
            if (shape.w() < 8 || shape.h() < 6) continue;
            Map<String, Object> annotation = new LinkedHashMap<>();
            annotation.put("id", "a-" + safeId(shape.id()));
            annotation.put("text", text.replace('\n', ' '));
            annotation.put("x", round(shape.x()));
            annotation.put("y", round(shape.y()));
            annotation.put("w", round(shape.w()));
            annotation.put("h", round(shape.h()));
            annotation.put("fontSize", round(shape.fontSize()));
            annotation.put("bold", shape.bold());
            annotations.add(annotation);
        }
        if (title.isBlank() && !nodes.isEmpty()) title = String.valueOf(nodes.get(0).get("name"));
        Map<String, Object> flow = new LinkedHashMap<>();
        flow.put("title", title);
        flow.put("width", round(width));
        flow.put("height", round(height));
        flow.put("lanes", lanes);
        flow.put("nodes", nodes);
        flow.put("edges", edges);
        flow.put("annotations", annotations);
        flow.put("stats", Map.of("nodes", nodes.size(), "edges", edges.size(), "lanes", lanes.size(), "annotations", annotations.size()));
        return new FlowResult(title, flow, nodes.size(), edges.size());
    }

    private static boolean isGenericText(String norm) {
        return norm.contains("活动任务图") || norm.equals("业务流程框架") || norm.contains("业务流程框架图") || norm.equals("图例");
    }

    private static String laneFor(List<Map<String, Object>> lanes, double x, double y) {
        for (Map<String, Object> lane : lanes) {
            double ly = ((Number) lane.get("y")).doubleValue(), lh = ((Number) lane.get("h")).doubleValue();
            double lx = ((Number) lane.get("x")).doubleValue(), lw = ((Number) lane.get("w")).doubleValue();
            if (y >= ly && y <= ly + lh && x >= lx && x <= lx + lw) return String.valueOf(lane.get("id"));
        }
        return null;
    }

    private static double boxDistance(RawShape a, RawShape b) {
        double ax = a.x() + a.w() / 2, ay = a.y() + a.h() / 2, bx = b.x() + b.w() / 2, by = b.y() + b.h() / 2;
        double dx = Math.max(0, Math.max(a.x() - (b.x() + b.w()), b.x() - (a.x() + a.w())));
        double dy = Math.max(0, Math.max(a.y() - (b.y() + b.h()), b.y() - (a.y() + a.h())));
        return Math.hypot(dx, dy) + Math.hypot(ax - bx, ay - by) * 0.05;
    }

    private static String cleanText(String text) {
        if (text == null) return "";
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\\R")) {
            String clean = line.replaceAll("[\\t\\r\\u00a0 ]+", " ").strip();
            if (!clean.isBlank()) lines.add(clean);
        }
        return String.join("\n", lines);
    }

    private static String cleanSingleLine(String text) { return cleanText(text).replace('\n', ' ').replaceAll(" +", " ").strip(); }

    private static String safeId(String id) {
        String value = id == null ? "" : id.replaceAll("[^A-Za-z0-9_-]", "");
        return value.isBlank() ? UUID.randomUUID().toString().substring(0, 8) : value;
    }

    Map<String, Object> toBpmn(Map<String, Object> flow) {
        List<Map<String, Object>> sourceLanes = listOfMaps(flow.get("lanes"));
        List<Map<String, Object>> sourceNodes = listOfMaps(flow.get("nodes"));
        List<Map<String, Object>> sourceEdges = listOfMaps(flow.get("edges"));
        List<Map<String, Object>> sourceAnnotations = listOfMaps(flow.get("annotations"));
        double laneHeight = 174, nodeHeight = 44;
        List<Map<String, Object>> lanes = new ArrayList<>();
        Map<String, Map<String, Object>> laneById = new HashMap<>();
        Map<String, Integer> laneIndex = new HashMap<>();
        for (int i = 0; i < sourceLanes.size(); i++) {
            Map<String, Object> source = sourceLanes.get(i);
            String id = String.valueOf(source.getOrDefault("id", "lane-" + i));
            Map<String, Object> lane = new LinkedHashMap<>();
            lane.put("id", id);
            lane.put("name", cleanSingleLine(String.valueOf(source.getOrDefault("name", "泳道" + (i + 1)))));
            lanes.add(lane);
            laneById.put(id, source);
            laneIndex.put(id, i);
        }
        Map<String, Map<String, Object>> sourceNodeById = new LinkedHashMap<>();
        for (Map<String, Object> node : sourceNodes) sourceNodeById.put(String.valueOf(node.get("id")), node);
        List<Map<String, Object>> nodes = new ArrayList<>();
        List<Map<String, Object>> placed = new ArrayList<>();
        for (Map<String, Object> source : sourceNodes) {
            String id = String.valueOf(source.get("id"));
            String sourceType = String.valueOf(source.getOrDefault("type", "task")).toLowerCase(Locale.ROOT);
            String type = switch (sourceType) {
                case "start", "end", "gateway", "event" -> sourceType;
                default -> "task";
            };
            double sx = number(source.get("x")), sy = number(source.get("y")), sw = number(source.get("w")), sh = number(source.get("h"));
            String laneId = source.get("laneId") == null ? null : String.valueOf(source.get("laneId"));
            if ((laneId == null || !laneById.containsKey(laneId)) && !lanes.isEmpty()) {
                double centerY = sy + sh / 2;
                double best = Double.MAX_VALUE;
                for (Map.Entry<String, Map<String, Object>> entry : laneById.entrySet()) {
                    Map<String, Object> lane = entry.getValue();
                    double ly = number(lane.get("y")), lh = Math.max(1, number(lane.get("h")));
                    double distance = centerY < ly ? ly - centerY : centerY > ly + lh ? centerY - (ly + lh) : 0;
                    if (distance < best) { best = distance; laneId = entry.getKey(); }
                }
            }
            double nx = Math.max(20, sx * 1.32);
            double ny;
            Map<String, Object> laneSource = laneId == null ? null : laneById.get(laneId);
            if (laneSource != null && laneIndex.containsKey(laneId)) {
                int index = laneIndex.get(laneId);
                double ly = number(laneSource.get("y")), lh = Math.max(1, number(laneSource.get("h")));
                double relative = Math.max(0, Math.min(1, (sy + sh / 2 - ly) / lh));
                ny = index * laneHeight + 38 + relative * 84;
            } else {
                ny = Math.max(20, sy * 0.85 + 30);
            }
            // Avoid stacking two BPMN nodes directly on top of each other after px conversion.
            final String resolvedLane = laneId;
            int guard = 0;
            while (guard++ < 20 && overlaps(placed, resolvedLane, nx, ny)) {
                ny += 52;
                if (ny > (laneSource != null && laneIndex.containsKey(laneId) ? laneIndex.get(laneId) * laneHeight + laneHeight - nodeHeight - 6 : 2000)) {
                    ny = laneSource != null && laneIndex.containsKey(laneId) ? laneIndex.get(laneId) * laneHeight + 38 : 30;
                    nx += 145;
                }
            }
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("id", id);
            node.put("type", type);
            String label = cleanSingleLine(String.valueOf(source.getOrDefault("name", "任务")));
            node.put("name", label.isBlank() ? "任务" : truncate(label, 160));
            node.put("x", round(nx));
            node.put("y", round(ny));
            if (laneId != null && laneById.containsKey(laneId)) node.put("laneId", laneId);
            nodes.add(node);
            placed.add(node);
        }
        List<Map<String, Object>> annotations = new ArrayList<>();
        for (Map<String, Object> source : sourceAnnotations) {
            String text = cleanSingleLine(String.valueOf(source.getOrDefault("text", "")));
            if (!text.isBlank() && text.length() <= 12) annotations.add(source);
        }
        Set<String> usedAnnotations = new HashSet<>();
        List<Map<String, Object>> edges = new ArrayList<>();
        Set<String> edgeIds = new HashSet<>();
        int edgeSequence = 0;
        for (Map<String, Object> source : sourceEdges) {
            String from = String.valueOf(source.get("from")), to = String.valueOf(source.get("to"));
            if (!sourceNodeById.containsKey(from) || !sourceNodeById.containsKey(to) || from.equals(to)) continue;
            edgeSequence++;
            String baseId = source.get("id") == null ? "e-" + edgeSequence : String.valueOf(source.get("id"));
            if (baseId.isBlank()) baseId = "e-" + edgeSequence;
            String edgeId = baseId;
            int suffix = 1;
            while (!edgeIds.add(edgeId)) edgeId = baseId + "-" + (suffix++);
            Map<String, Object> edge = new LinkedHashMap<>();
            edge.put("id", edgeId);
            edge.put("from", from);
            edge.put("to", to);
            String label = nearestConditionLabel(sourceNodeById.get(from), sourceNodeById.get(to), annotations, usedAnnotations);
            if (!label.isBlank()) edge.put("label", label);
            edges.add(edge);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("lanes", lanes);
        result.put("nodes", nodes);
        result.put("edges", edges);
        return result;
    }

    private static String[] inferEndpoints(RawShape connector, List<RawShape> shapes, Set<String> referenced) {
        double w = connector.w(), h = connector.h();
        if (w <= 0 && h <= 0) return new String[] {null, null};
        double cx = connector.x() + w / 2, cy = connector.y() + h / 2;
        double rotation = Math.toRadians(connector.rotation());
        double cos = Math.cos(rotation), sin = Math.sin(rotation);
        double startX = connector.flipH() ? w : 0, startY = connector.flipV() ? h : 0;
        double endX = connector.flipH() ? 0 : w, endY = connector.flipV() ? 0 : h;
        double localSx = startX - w / 2, localSy = startY - h / 2;
        double localEx = endX - w / 2, localEy = endY - h / 2;
        double[] start = {cx + localSx * cos - localSy * sin, cy + localSx * sin + localSy * cos};
        double[] end = {cx + localEx * cos - localEy * sin, cy + localEx * sin + localEy * cos};
        RawShape startShape = nearestShape(start[0], start[1], shapes, referenced, null);
        RawShape endShape = nearestShape(end[0], end[1], shapes, referenced, startShape == null ? null : startShape.id());
        return new String[] {startShape == null ? null : startShape.id(), endShape == null ? null : endShape.id()};
    }

    private static RawShape nearestShape(double x, double y, List<RawShape> shapes, Set<String> referenced, String excludeId) {
        RawShape best = null;
        double bestDistance = Double.MAX_VALUE;
        for (RawShape shape : shapes) {
            if (shape.id().isBlank() || shape.id().equals(excludeId) || !referenced.contains(shape.id())) continue;
            if (shape.w() > 320 || shape.h() > 120) continue;
            double dx = x < shape.x() ? shape.x() - x : x > shape.x() + shape.w() ? x - (shape.x() + shape.w()) : 0;
            double dy = y < shape.y() ? shape.y() - y : y > shape.y() + shape.h() ? y - (shape.y() + shape.h()) : 0;
            double distance = Math.hypot(dx, dy);
            if (distance <= 24 && distance < bestDistance) { bestDistance = distance; best = shape; }
        }
        return best;
    }

    private static boolean laneIdEquals(String a, String b) { return a == null ? b == null : a.equals(b); }

    private static boolean overlaps(List<Map<String, Object>> placed, String laneId, double x, double y) {
        for (Map<String, Object> other : placed) {
            if (!laneIdEquals(other.get("laneId") == null ? null : String.valueOf(other.get("laneId")), laneId)) continue;
            if (Math.abs(number(other.get("x")) - x) < 128 && Math.abs(number(other.get("y")) - y) < 48) return true;
        }
        return false;
    }

    private static String nearestConditionLabel(Map<String, Object> from, Map<String, Object> to, List<Map<String, Object>> annotations, Set<String> used) {
        if (from == null || to == null) return "";
        double fx = number(from.get("x")) + number(from.get("w")) / 2, fy = number(from.get("y")) + number(from.get("h")) / 2;
        double tx = number(to.get("x")) + number(to.get("w")) / 2, ty = number(to.get("y")) + number(to.get("h")) / 2;
        double mx = (fx + tx) / 2, my = (fy + ty) / 2;
        Map<String, Object> best = null;
        double bestDistance = Double.MAX_VALUE;
        for (Map<String, Object> note : annotations) {
            String key = String.valueOf(note.get("id"));
            if (used.contains(key)) continue;
            String text = cleanSingleLine(String.valueOf(note.getOrDefault("text", "")));
            if (text.isBlank() || text.length() > 12) continue;
            double ax = number(note.get("x")) + number(note.get("w")) / 2, ay = number(note.get("y")) + number(note.get("h")) / 2;
            double distance = Math.hypot(ax - mx, ay - my);
            if (distance < bestDistance) { bestDistance = distance; best = note; }
        }
        if (best != null && bestDistance <= 100) {
            used.add(String.valueOf(best.get("id")));
            return cleanSingleLine(String.valueOf(best.get("text")));
        }
        return "";
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> listOfMaps(Object value) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) if (item instanceof Map<?, ?> map) result.add((Map<String, Object>) map);
        }
        return result;
    }

    private static double number(Object value) { return number(value, 0); }

    private static double number(Object value, double fallback) {
        if (value == null) return fallback;
        if (value instanceof Number n) return n.doubleValue();
        try { return Double.parseDouble(String.valueOf(value)); }
        catch (NumberFormatException ex) { return fallback; }
    }

    private static double round(double value) { return Math.round(value * 10.0) / 10.0; }
}
