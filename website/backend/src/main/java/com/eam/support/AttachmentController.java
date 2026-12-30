package com.eam.support;

import com.eam.security.Access;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/attachments")
public class AttachmentController {
    private static final long MAX_FILE_SIZE = 5L * 1024 * 1024;
    private static final Map<String, String> ALLOWED_TYPES = Map.of(
            "pdf", "application/pdf", "png", "image/png", "jpg", "image/jpeg",
            "jpeg", "image/jpeg", "txt", "text/plain", "csv", "text/csv");

    private final JdbcTemplate jdbc;
    private final Path directory;

    public AttachmentController(JdbcTemplate jdbc, @Value("${eam.attachment-dir:./data/attachments}") String directory) {
        this.jdbc = jdbc;
        this.directory = Path.of(directory).toAbsolutePath().normalize();
    }

    public record Attachment(String id, String fileName, String mediaType, long sizeBytes, String sha256,
                             OffsetDateTime createdAt) {}

    @GetMapping
    public List<Attachment> list() {
        var user = Access.user();
        if (user.role().equals("ADMIN")) {
            return query("org_id = ?", user.orgId());
        }
        return query("org_id = ? AND owner_id = ?", user.orgId(), user.id());
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Attachment upload(@RequestParam MultipartFile file) throws IOException {
        Access.require("ADMIN", "DESIGNER", "REVIEWER");
        var user = Access.user();
        String name = file.getOriginalFilename();
        if (name == null || name.length() > 240 || name.contains("/") || name.contains("\\")
                || name.chars().anyMatch(Character::isISOControl) || !name.contains(".")) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Invalid file name");
        }
        if (file.isEmpty() || file.getSize() > MAX_FILE_SIZE) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "File must contain 1 byte to 5 MiB");
        }
        String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        String type = ALLOWED_TYPES.get(ext);
        byte[] content = file.getBytes();
        if (type == null || !validSignature(ext, content)) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "File type or content is not allowed");
        }
        String id = UUID.randomUUID().toString();
        String checksum = digest(content);
        Files.createDirectories(directory);
        Path destination = Files.createFile(directory.resolve(id));
        try {
            Files.write(destination, content, StandardOpenOption.WRITE);
            jdbc.update("""
                    INSERT INTO eam_attachment (id, org_id, owner_id, file_name, media_type, size_bytes, sha256)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, id, user.orgId(), user.id(), name, type, content.length, checksum);
        } catch (IOException | RuntimeException failure) {
            Files.deleteIfExists(destination);
            throw failure;
        }
        return get(id);
    }

    @GetMapping("/{id}")
    public Attachment get(@PathVariable String id) {
        var user = Access.user();
        List<Attachment> results = user.role().equals("ADMIN")
                ? query("id = ? AND org_id = ?", id, user.orgId())
                : query("id = ? AND org_id = ? AND owner_id = ?", id, user.orgId(), user.id());
        return results.stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Attachment not found"));
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<Resource> download(@PathVariable String id) {
        return stream(get(id));
    }

    /** 按机构读取附件，供已校验业务对象访问权限的接口复用。 */
    public ResponseEntity<Resource> downloadInOrganization(String orgId, String id) {
        List<Attachment> results = query("id = ? AND org_id = ?", id, orgId);
        return stream(results.stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Attachment not found")));
    }

    private ResponseEntity<Resource> stream(Attachment attachment) {
        Resource resource = new FileSystemResource(directory.resolve(attachment.id()));
        if (!resource.isReadable()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Attachment content not available");
        }
        String disposition = ContentDisposition.attachment()
                .filename(attachment.fileName(), StandardCharsets.UTF_8).build().toString();
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, disposition)
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(attachment.sizeBytes()).body(resource);
    }

    private List<Attachment> query(String predicate, Object... parameters) {
        return jdbc.query("""
                SELECT id, file_name, media_type, size_bytes, sha256, created_at
                FROM eam_attachment WHERE
                """ + predicate + " ORDER BY created_at DESC FETCH FIRST 100 ROWS ONLY", (rs, rowNum) -> new Attachment(
                rs.getString("id"), rs.getString("file_name"), rs.getString("media_type"), rs.getLong("size_bytes"),
                rs.getString("sha256"), rs.getObject("created_at", OffsetDateTime.class)), parameters);
    }

    private boolean validSignature(String ext, byte[] content) {
        return switch (ext) {
            case "pdf" -> prefix(content, 0x25, 0x50, 0x44, 0x46, 0x2d);
            case "png" -> prefix(content, 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a);
            case "jpg", "jpeg" -> prefix(content, 0xff, 0xd8, 0xff);
            case "txt", "csv" -> validText(content);
            default -> false;
        };
    }

    private boolean prefix(byte[] content, int... signature) {
        if (content.length < signature.length) return false;
        for (int i = 0; i < signature.length; i++) {
            if (Byte.toUnsignedInt(content[i]) != signature[i]) return false;
        }
        return true;
    }

    private boolean validText(byte[] content) {
        try {
            String value = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
            return value.indexOf('\0') < 0;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    private String digest(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
