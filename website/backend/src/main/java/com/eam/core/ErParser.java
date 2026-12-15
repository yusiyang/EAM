package com.eam.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.InflaterInputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

@Component
class ErParser {
    private static final Pattern CIRCLED = Pattern.compile("^[\\s\\u2460-\\u2473\\u3251-\\u32b0@①②③④⑤⑥⑦⑧⑨⑩⑪⑫⑬⑭⑮⑯⑰⑱⑲⑳]+");
    private static final Pattern KEY_WORD = Pattern.compile("(?i)^((?:PK|FK|UK)(?:[\\s/、,]+|$))+");

    static String norm(String value) {
        if (value == null) return "";
        return value.replaceAll("\\s+", "").replace('（', '(').replace('）', ')').strip();
    }

    static String plain(String html) {
        if (html == null) return "";
        String value = html.replaceAll("(?i)<br\\s*/?>", "\n").replaceAll("(?i)</(div|p|li|tr)>", "\n");
        value = value.replaceAll("<[^>]+>", " ");
        value = HtmlUtils.htmlUnescape(value).replace('\u00a0', ' ');
        return value.replaceAll("[\\t\\r ]+", " ").replaceAll(" *\\n *", "\n").trim();
    }

    private static List<String> lines(String html) {
        var result = new ArrayList<String>();
        for (String line : plain(html).split("\\n")) {
            String clean = line.strip();
            if (!clean.isBlank()) result.add(clean);
        }
        return result;
    }

    private static String titleLine(String html) {
        List<String> rows = lines(html);
        return rows.isEmpty() ? "" : CIRCLED.matcher(rows.get(0)).replaceFirst("").strip();
    }

    private static Document xml(byte[] bytes) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            return factory.newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
        } catch (Exception ex) {
            throw new IllegalArgumentException("Draw.io XML 无法解析：" + ex.getMessage(), ex);
        }
    }

    private static void collectModels(Element diagram, List<Element> models) {
        NodeList all = diagram.getElementsByTagName("mxGraphModel");
        for (int i = 0; i < all.getLength(); i++) models.add((Element) all.item(i));
        if (!models.isEmpty()) return;
        StringBuilder text = new StringBuilder();
        NodeList children = diagram.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() == Node.TEXT_NODE || child.getNodeType() == Node.CDATA_SECTION_NODE) text.append(child.getNodeValue());
        }
        String raw = text.toString().strip();
        if (raw.isEmpty()) return;
        try {
            byte[] xmlBytes = raw.getBytes(StandardCharsets.UTF_8);
            if (!raw.startsWith("<")) {
                String decoded = raw;
                if (!decoded.contains("<")) {
                    byte[] deflated = Base64.getMimeDecoder().decode(decoded);
                    try (var input = new InflaterInputStream(new ByteArrayInputStream(deflated)); var out = new ByteArrayOutputStream()) {
                        input.transferTo(out);
                        decoded = out.toString(StandardCharsets.UTF_8);
                    }
                }
                if (decoded.startsWith("%3C") || decoded.startsWith("%3c")) decoded = URLDecoder.decode(decoded, StandardCharsets.UTF_8);
                xmlBytes = decoded.getBytes(StandardCharsets.UTF_8);
            }
            Document document = xml(xmlBytes);
            NodeList inner = document.getElementsByTagName("mxGraphModel");
            for (int i = 0; i < inner.getLength(); i++) models.add((Element) inner.item(i));
        } catch (Exception ex) {
            throw new IllegalArgumentException("Draw.io 页面解码失败：" + ex.getMessage(), ex);
        }
    }

    Map<String, Object> parse(byte[] bytes, String fileName, String fallbackTopic) {
        Document document = xml(bytes);
        List<Element> diagrams = new ArrayList<>();
        NodeList diagramNodes = document.getElementsByTagName("diagram");
        for (int i = 0; i < diagramNodes.getLength(); i++) diagrams.add((Element) diagramNodes.item(i));
        if (diagrams.isEmpty()) {
            Element root = document.getDocumentElement();
            if (root != null && "mxGraphModel".equals(root.getTagName())) {
                var wrapper = document.createElement("diagram");
                wrapper.appendChild(root.cloneNode(true));
                diagrams.add(wrapper);
            } else {
                throw new IllegalArgumentException("文件中没有可识别的 Draw.io 页面");
            }
        }
        String fileTopic = fallbackTopic == null || fallbackTopic.isBlank() ? topicFromName(fileName) : fallbackTopic.strip();
        List<Map<String, Object>> pages = new ArrayList<>();
        int pageNo = 0;
        for (Element diagram : diagrams) {
            pageNo++;
            List<Element> models = new ArrayList<>();
            collectModels(diagram, models);
            if (models.isEmpty()) throw new IllegalArgumentException("第 " + pageNo + " 页缺少 mxGraphModel");
            String pageName = diagram.getAttribute("name");
            String topic = fileTopic;
            if (pageName != null && pageName.contains("实体模型")) topic = pageName.replaceFirst("实体模型.*$", "").replaceFirst("^.*公司[-—]", "").strip();
            if (topic == null || topic.isBlank()) topic = pageName == null || pageName.isBlank() ? fileTopic : pageName;
            Map<String, Object> page = parsePage(models.get(0), topic, pageName, pageNo);
            pages.add(page);
        }
        String topic = String.valueOf(pages.get(0).get("topic"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("fileName", fileName);
        result.put("topic", topic);
        result.put("pages", pages);
        result.put("diagramName", diagrams.size() == 1 && !diagrams.get(0).getAttribute("name").isBlank() ? diagrams.get(0).getAttribute("name") : topic + "实体模型");
        return result;
    }

    static String topicFromName(String fileName) {
        String name = fileName == null ? "" : fileName.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        name = name.replaceAll("(?i)\\.drawio$|\\.xml$", "");
        if (name.contains("公司-")) name = name.substring(name.indexOf("公司-") + 3);
        if (name.contains("-实体模型")) name = name.substring(0, name.indexOf("-实体模型"));
        name = name.replaceFirst("^.*公司[-—]", "");
        return name.isBlank() ? "未分类专题" : name.strip();
    }

    private Map<String, Object> parsePage(Element model, String topic, String pageName, int pageNo) {
        List<Element> cells = new ArrayList<>();
        NodeList allCells = model.getElementsByTagName("mxCell");
        for (int i = 0; i < allCells.getLength(); i++) {
            Element cell = (Element) allCells.item(i);
            cells.add(cell);
        }
        Map<String, Element> firstById = new LinkedHashMap<>();
        Set<String> duplicateIds = new LinkedHashSet<>();
        for (Element cell : cells) {
            String id = cell.getAttribute("id");
            if (id.isBlank()) continue;
            if (firstById.containsKey(id)) duplicateIds.add(id);
            else firstById.put(id, cell);
        }
        Map<String, Object> geometryMap = new LinkedHashMap<>();
        List<Map<String, Object>> nodes = new ArrayList<>();
        List<Map<String, Object>> edges = new ArrayList<>();
        List<Map<String, Object>> cards = new ArrayList<>();
        Set<String> objectNames = new LinkedHashSet<>();
        List<Map<String, Object>> notes = new ArrayList<>();
        Map<String, Map<String, Object>> cardByNodeId = new LinkedHashMap<>();
        for (int index = 0; index < cells.size(); index++) {
            Element cell = cells.get(index);
            String id = cell.getAttribute("id");
            String value = cell.getAttribute("value");
            String style = cell.getAttribute("style");
            Element geometry = child(cell, "mxGeometry");
            Map<String, Object> box = null;
            if (geometry != null) {
                box = new LinkedHashMap<>();
                box.put("x", number(geometry.getAttribute("x")));
                box.put("y", number(geometry.getAttribute("y")));
                box.put("w", number(geometry.getAttribute("width")));
                box.put("h", number(geometry.getAttribute("height")));
                geometryMap.put(id, box);
            }
            boolean isVertex = "1".equals(cell.getAttribute("vertex")) || geometry != null && !"1".equals(cell.getAttribute("edge"));
            boolean isEdge = "1".equals(cell.getAttribute("edge"));
            if (isVertex) {
                Map<String, Object> node = new LinkedHashMap<>();
                node.put("id", id);
                node.put("parent", cell.getAttribute("parent"));
                node.put("label", plain(value));
                node.put("style", compactStyle(style));
                if (box != null) node.putAll(box);
                nodes.add(node);
            }
            if (isEdge) {
                Map<String, Object> edge = new LinkedHashMap<>();
                edge.put("id", id);
                edge.put("occurrence", index + 1);
                edge.put("source", cell.getAttribute("source"));
                edge.put("target", cell.getAttribute("target"));
                edge.put("label", plain(value));
                edge.put("style", compactStyle(style));
                edges.add(edge);
            }
            if (id.startsWith("e_") && id.endsWith("_b")) {
                String key = id.substring(2, id.length() - 2);
                Element header = firstById.get("e_" + key + "_h");
                String title = header == null ? key : titleLine(header.getAttribute("value"));
                if (title.isBlank()) title = key;
                Map<String, Object> card = new LinkedHashMap<>();
                card.put("key", key);
                card.put("nodeId", "e_" + key);
                card.put("title", title);
                card.put("rawTitle", header == null ? "" : header.getAttribute("value"));
                card.put("core", isCore(firstById.get("e_" + key), header));
                card.put("style", compactStyle(firstById.get("e_" + key) == null ? style : firstById.get("e_" + key).getAttribute("style")));
                card.put("bbox", cardBox(key, id, firstById, geometryMap));
                Map<String, Object> fieldLine = new LinkedHashMap<>();
                List<Map<String, Object>> fields = new ArrayList<>();
                int ordinal = 0;
                for (String line : lines(value)) {
                    ordinal++;
                    boolean pk = false, fk = false;
                    Matcher matcher = KEY_WORD.matcher(line);
                    String rest = line;
                    if (matcher.find()) {
                        String prefix = matcher.group().toUpperCase(Locale.ROOT);
                        pk = prefix.contains("PK");
                        fk = prefix.contains("FK");
                        rest = line.substring(matcher.end()).strip();
                    }
                    if (rest.isBlank()) rest = line;
                    Map<String, Object> field = new LinkedHashMap<>();
                    field.put("ordinal", ordinal);
                    field.put("name", rest);
                    field.put("raw", line);
                    field.put("pk", pk);
                    field.put("fk", fk);
                    field.put("type", null);
                    field.put("definition", null);
                    field.put("source", Map.of("cardKey", key, "line", ordinal, "raw", line));
                    fields.add(field);
                }
                card.put("fields", fields);
                card.put("rawFields", value);
                cards.add(card);
                cardByNodeId.put("e_" + key, card);
                // Retain parsed field count in a diagnostic map for completeness checking.
                fieldLine.put("key", key);
                fieldLine.put("count", ordinal);
            }
            if (id.startsWith("bo_") && !id.contains("_band") && isVertex) {
                String objectName = titleLine(value);
                if (!objectName.isBlank()) objectNames.add(objectName);
            }
            if (id.startsWith("todo") || (plain(value).contains("待确认事项"))) {
                List<String> todoLines = lines(value);
                if (!todoLines.isEmpty()) {
                    Map<String, Object> note = new LinkedHashMap<>();
                    note.put("nodeId", id);
                    note.put("text", String.join("\n", todoLines));
                    notes.add(note);
                }
            }
        }
        // Resolve edge endpoints against entity cards and keep occurrence identity.
        for (Map<String, Object> edge : edges) {
            String source = String.valueOf(edge.get("source"));
            String target = String.valueOf(edge.get("target"));
            Map<String, Object> sourceCard = cardByNodeId.get(source);
            Map<String, Object> targetCard = cardByNodeId.get(target);
            if (sourceCard != null && targetCard != null) {
                edge.put("sourceKey", sourceCard.get("key"));
                edge.put("targetKey", targetCard.get("key"));
                edge.put("entityEdge", true);
            } else {
                edge.put("entityEdge", false);
                edge.put("classification", "NON_ENTITY_LINE");
            }
        }
        int fieldCount = cards.stream().mapToInt(card -> ((List<?>) card.get("fields")).size()).sum();
        int entityEdges = (int) edges.stream().filter(edge -> Boolean.TRUE.equals(edge.get("entityEdge"))).count();
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("nodes", nodes.size());
        stats.put("edges", edges.size());
        stats.put("cards", cards.size());
        stats.put("fields", fieldCount);
        stats.put("entityEdges", entityEdges);
        stats.put("pk", cards.stream().mapToInt(card -> (int) ((List<?>) card.get("fields")).stream().filter(field -> Boolean.TRUE.equals(((Map<?, ?>) field).get("pk"))).count()).sum());
        stats.put("fk", cards.stream().mapToInt(card -> (int) ((List<?>) card.get("fields")).stream().filter(field -> Boolean.TRUE.equals(((Map<?, ?>) field).get("fk"))).count()).sum());
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("pageNo", pageNo);
        page.put("name", pageName == null || pageName.isBlank() ? topic + "实体模型" : pageName);
        page.put("topic", topic);
        page.put("nodes", nodes);
        page.put("edges", edges);
        page.put("cards", cards);
        page.put("objects", new ArrayList<>(objectNames));
        page.put("notes", notes);
        page.put("duplicateIds", new ArrayList<>(duplicateIds));
        page.put("stats", stats);
        return page;
    }

    private static boolean isCore(Element container, Element header) {
        String style = (container == null ? "" : container.getAttribute("style")) + (header == null ? "" : header.getAttribute("style"));
        String lower = style.toLowerCase(Locale.ROOT);
        return lower.contains("fff2cc") || lower.contains("fillcolor=#fff2cc");
    }

    private Map<String, Object> cardBox(String key, String bodyId, Map<String, Element> firstById, Map<String, Object> geometryMap) {
        for (String id : List.of("e_" + key, bodyId, "e_" + key + "_h")) {
            Object raw = geometryMap.get(id);
            if (raw instanceof Map<?, ?> map && map.get("w") instanceof Number w && w.doubleValue() > 0 && map.get("h") instanceof Number h && h.doubleValue() > 0) {
                Map<String, Object> copy = new LinkedHashMap<>();
                copy.put("x", map.get("x"));
                copy.put("y", map.get("y"));
                copy.put("w", w);
                copy.put("h", h);
                return copy;
            }
        }
        return Map.of("x", 0, "y", 0, "w", 260, "h", 160);
    }

    private static Element child(Element parent, String tag) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node instanceof Element element && tag.equals(element.getTagName())) return element;
        }
        return null;
    }

    private static double number(String value) {
        try {
            return value == null || value.isBlank() ? 0 : Double.parseDouble(value);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private static String compactStyle(String style) {
        if (style == null) return "";
        // Keep visual attributes needed for faithful read-only rendering.
        return style.length() > 1200 ? style.substring(0, 1200) : style;
    }
}
