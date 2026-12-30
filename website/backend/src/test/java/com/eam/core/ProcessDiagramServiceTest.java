package com.eam.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.eam.security.Access.CurrentUser;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:eam-process-test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "eam.demo.enabled=true",
        "eam.demo.password=local-test-password",
        "eam.bootstrap.username=admin",
        "eam.bootstrap.password=local-test-password",
        "eam.bootstrap.org-id=process-test-org",
        "eam.import-dir=./target/process-test-data"
})
class ProcessDiagramServiceTest {
    @Autowired ProcessDiagramService service;
    @Autowired JdbcTemplate jdbc;

    private byte[] pptx() throws Exception {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            add(zip, "ppt/presentation.xml", """
                    <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                    <p:sldSz cx="12192000" cy="6858000"/></p:presentation>
                    """);
            add(zip, "ppt/slides/slide1.xml", """
                    <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                    <p:cSld><p:spTree>
                    <p:sp><p:nvSpPr><p:cNvPr id="5" name="title"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                      <p:spPr><a:xfrm><a:off x="409575" y="657225"/><a:ext cx="3800000" cy="285750"/></a:xfrm><a:prstGeom prst="rect"/></p:spPr>
                      <p:txBody><a:p><a:r><a:rPr sz="1800" b="1"/><a:t>测试流程</a:t></a:r></a:p></p:txBody></p:sp>
                    <p:sp><p:nvSpPr><p:cNvPr id="6" name="lane"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                      <p:spPr><a:xfrm><a:off x="66675" y="952500"/><a:ext cx="1238250" cy="762000"/></a:xfrm><a:prstGeom prst="roundRect"/><a:solidFill><a:srgbClr val="706499"/></a:solidFill></p:spPr>
                      <p:txBody><a:p><a:r><a:t>角色A</a:t></a:r></a:p></p:txBody></p:sp>
                    <p:sp><p:nvSpPr><p:cNvPr id="4" name="start"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                      <p:spPr><a:xfrm><a:off x="952500" y="1143000"/><a:ext cx="228600" cy="228600"/></a:xfrm><a:prstGeom prst="ellipse"/></p:spPr><p:txBody><a:p/></p:txBody></p:sp>
                    <p:sp><p:nvSpPr><p:cNvPr id="7" name="start-label"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                      <p:spPr><a:xfrm><a:off x="1238250" y="1143000"/><a:ext cx="762000" cy="190500"/></a:xfrm><a:prstGeom prst="rect"/></p:spPr>
                      <p:txBody><a:p><a:r><a:rPr sz="1000"/><a:t>开始事件</a:t></a:r></a:p></p:txBody></p:sp>
                    <p:sp><p:nvSpPr><p:cNvPr id="2" name="task1"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                      <p:spPr><a:xfrm><a:off x="1905000" y="1143000"/><a:ext cx="1333500" cy="381000"/></a:xfrm><a:prstGeom prst="roundRect"/><a:solidFill><a:srgbClr val="FFF2CC"/></a:solidFill></p:spPr>
                      <p:txBody><a:p><a:r><a:rPr sz="1100"/><a:t>受理申请</a:t></a:r></a:p></p:txBody></p:sp>
                    <p:sp><p:nvSpPr><p:cNvPr id="3" name="task2"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                      <p:spPr><a:xfrm><a:off x="4762500" y="1143000"/><a:ext cx="1333500" cy="381000"/></a:xfrm><a:prstGeom prst="roundRect"/></p:spPr>
                      <p:txBody><a:p><a:r><a:rPr sz="1100"/><a:t>审核申请</a:t></a:r></a:p></p:txBody></p:sp>
                    <p:cxnSp><p:nvCxnSpPr><p:cNvPr id="20" name="c1"/><p:cNvCxnSpPr><a:stCxn id="4" idx="3"/><a:endCxn id="2" idx="1"/></p:cNvCxnSpPr><p:nvPr/></p:nvCxnSpPr>
                      <p:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="10" cy="10"/></a:xfrm><a:prstGeom prst="straightConnector1"/><a:ln><a:tailEnd type="arrow"/></a:ln></p:spPr></p:cxnSp>
                    <p:cxnSp><p:nvCxnSpPr><p:cNvPr id="21" name="c2"/><p:cNvCxnSpPr><a:stCxn id="2" idx="3"/><a:endCxn id="3" idx="1"/></p:cNvCxnSpPr><p:nvPr/></p:nvCxnSpPr>
                      <p:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="10" cy="10"/></a:xfrm><a:prstGeom prst="straightConnector1"/><a:ln><a:tailEnd type="arrow"/></a:ln></p:spPr></p:cxnSp>
                    </p:spTree></p:cSld></p:sld>
                    """);
        }
        return out.toByteArray();
    }

    private static void add(ZipOutputStream zip, String name, String content) throws Exception {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    @Test
    void extractsRealFlowFromPptxAndMapsProcessAsset() throws Exception {
        String org = "process-test-org";
        String baseline = "process-base-1", assetId = "22222222-2222-4222-8222-222222222222", fileId = "33333333-3333-4333-8333-333333333333";
        OffsetDateTime ts = OffsetDateTime.now();
        jdbc.update("INSERT INTO eam_baseline (id, org_id, sequence_number, previous_id, created_at) VALUES (?, ?, 1, NULL, ?)", baseline, org, ts);
        jdbc.update("INSERT INTO eam_asset (id, org_id, domain, asset_type, code, current_version) VALUES (?, ?, 'BUSINESS', 'PROCESS', 'PROC-TEST', 1)", assetId, org);
        jdbc.update("INSERT INTO eam_asset_version (org_id, asset_id, version_number, asset_name, status, attributes_json, created_at) VALUES (?, ?, 1, '测试流程', 'ACTIVE', '{}', ?)", org, assetId, ts);
        jdbc.update("INSERT INTO eam_baseline_member (org_id, baseline_id, asset_id, version_number) VALUES (?, ?, ?, 1)", org, baseline, assetId);
        jdbc.update("UPDATE eam_org_scope SET current_baseline_id = ? WHERE org_id = ?", baseline, org);
        String key = org + "/batch/files/" + fileId;
        Path stored = Path.of("./target/process-test-data", key).toAbsolutePath().normalize();
        Files.createDirectories(stored.getParent());
        Files.write(stored, pptx());
        jdbc.update("""
                INSERT INTO eam_source_file (id, org_id, batch_id, relative_path, file_name, sha256, size_bytes, media_kind, storage_key, topic, state, created_at)
                VALUES (?, ?, 'batch', '02-流程模型/01-测试/2.11活动任务图_测试_V0.7.pptx', '2.11活动任务图_测试_V0.7.pptx', 'sha', 100, 'pptx', ?, '测试', 'PARSED', ?)
                """, fileId, org, key, ts);
        String adminId = jdbc.queryForObject("SELECT id FROM eam_user WHERE org_id = ? AND username = 'admin'", String.class, org);
        CurrentUser admin = new CurrentUser(adminId, "admin", "Admin", "ADMIN", org);
        Map<String, Object> stats = service.rebuild(admin);
        assertThat(stats.get("processedFiles")).isEqualTo(1);
        assertThat(stats.get("flows")).isEqualTo(1);
        assertThat(stats.get("matchedFlows")).isEqualTo(1);
        List<Map<String, Object>> diagrams = service.diagrams(admin, assetId);
        assertThat(diagrams).hasSize(1);
        Map<String, Object> flow = (Map<String, Object>) diagrams.get(0).get("flow");
        assertThat((List<?>) flow.get("nodes")).hasSize(3);
        assertThat((List<?>) flow.get("edges")).hasSize(2);
        assertThat((List<?>) flow.get("lanes")).hasSize(1);
        assertThat(flow.toString()).contains("受理申请", "审核申请", "开始事件");
        Map<String, Object> bpmn = (Map<String, Object>) diagrams.get(0).get("bpmn");
        assertThat((List<?>) bpmn.get("nodes")).hasSize(3);
        assertThat((List<?>) bpmn.get("edges")).hasSize(2);
        assertThat((List<?>) bpmn.get("lanes")).hasSize(1);
        assertThat(bpmn.toString()).contains("start", "task", "受理申请", "角色A");

        String importedId = String.valueOf(diagrams.get(0).get("id"));
        String manualId = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO eam_process_source_diagram (id, org_id, asset_id, title, origin, status,
                    replaces_import_id, current_version, created_by, created_at, updated_at, legacy_local_id)
                VALUES (?, ?, ?, '人工源图', 'DRAW', 'ACTIVE', ?, 1, ?, ?, ?, NULL)
                """, manualId, org, assetId, importedId, admin.id(), ts, ts);
        jdbc.update("""
                INSERT INTO eam_process_source_diagram_version (id, org_id, diagram_id, version_no, content_kind,
                    flow_json, created_by, created_at)
                VALUES (?, ?, ?, 1, 'FLOW', '{}', ?, ?)
                """, UUID.randomUUID().toString(), org, manualId, admin.id(), ts);

        service.rebuild(admin);
        List<Map<String, Object>> rebuilt = service.diagrams(admin, assetId);
        assertThat(rebuilt).hasSize(1);
        assertThat(String.valueOf(rebuilt.get(0).get("id"))).isEqualTo(importedId);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM eam_process_source_diagram WHERE org_id = ? AND id = ? AND replaces_import_id = ?",
                Integer.class, org, manualId, importedId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM eam_process_source_diagram_version WHERE org_id = ? AND diagram_id = ?",
                Integer.class, org, manualId)).isEqualTo(1);
    }
}
