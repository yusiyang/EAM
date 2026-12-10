package com.eam.support;

import com.eam.security.Access;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin")
class AdminBackupController {
    @GetMapping(value = "/backups", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    ResponseEntity<byte[]> backup() {
        Access.require("ADMIN");
        try {
            String binary = System.getenv().getOrDefault("EAM_PG_DUMP", "pg_dump");
            String host = System.getenv().getOrDefault("EAM_DB_HOST", "127.0.0.1");
            String port = System.getenv().getOrDefault("EAM_DB_PORT", "5432");
            String database = System.getenv().getOrDefault("EAM_DB_NAME", "eam");
            String username = System.getenv().getOrDefault("EAM_DB_USER", "eam");
            String password = System.getenv().getOrDefault("SPRING_DATASOURCE_PASSWORD", System.getenv().getOrDefault("EAM_DB_PASSWORD", ""));
            var builder = new ProcessBuilder(binary, "--no-owner", "--no-privileges", "--format=plain",
                    "--host", host, "--port", port, "--username", username, "--dbname", database);
            builder.environment().put("PGPASSWORD", password);
            builder.redirectErrorStream(true);
            var process = builder.start();
            byte[] output = process.getInputStream().readAllBytes();
            int exit = process.waitFor();
            if (exit != 0) {
                String detail = new String(output, StandardCharsets.UTF_8);
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                        "Database backup failed: " + detail.substring(0, Math.min(detail.length(), 240)));
            }
            String name = "eam-backup-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".sql";
            return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                    .filename(name, StandardCharsets.UTF_8).build().toString()).body(output);
        } catch (IOException exception) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Database backup tool is unavailable");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Database backup was interrupted");
        }
    }
}
