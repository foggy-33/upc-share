package cn.upcshare.downloadsite.service;

import cn.upcshare.downloadsite.config.AppProperties;
import cn.upcshare.downloadsite.support.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

@Service
public class UploadReviewService {
    private static final Logger log = LoggerFactory.getLogger(UploadReviewService.class);

    private final JdbcTemplate jdbc;
    private final Path resourcesDir;

    public UploadReviewService(JdbcTemplate jdbc, AppProperties props) {
        this.jdbc = jdbc;
        this.resourcesDir = Path.of(props.getResourcesDir()).toAbsolutePath().normalize();
    }

    @Transactional
    public void approve(String id, Set<String> categories) {
        decide(id, categories, "approved", "");
    }

    @Transactional
    public void reject(String id, Set<String> categories, Object reason) {
        String text = reason instanceof String value ? value.strip() : "";
        if (text.isEmpty() || text.codePointCount(0, text.length()) > 500) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Please enter a rejection reason of 1 to 500 characters");
        }
        decide(id, categories, "rejected", text);
    }

    private void decide(String id, Set<String> categories, String decision, String reason) {
        var rows = jdbc.query("""
                SELECT original_name, file_path, category, status, uploader, uploader_uid
                FROM files WHERE id=? FOR UPDATE
                """, (rs, row) -> new PendingFile(rs.getString("original_name"), rs.getString("file_path"),
                rs.getString("category"), rs.getString("status"), rs.getString("uploader"), rs.getString("uploader_uid")), id);
        if (rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND, "File not found");
        var file = rows.get(0);
        if (!categories.contains("*") && (file.category() == null || !categories.contains(file.category()))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "File is outside your review scope");
        }
        if (!"pending".equals(file.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "This file has already been reviewed");
        }
        int changed = jdbc.update("UPDATE files SET status=? WHERE id=? AND status='pending'", decision, id);
        if (changed != 1) throw new ApiException(HttpStatus.CONFLICT, "This file has already been reviewed");

        if (file.uploaderUid() != null) {
            jdbc.update("""
                    INSERT INTO upload_review_notifications (user_id,filename,status,reason)
                    SELECT uid,?,?,? FROM users WHERE uid=?
                    """, file.filename(), decision, reason, file.uploaderUid());
        } else if (file.uploader() != null && !file.uploader().isBlank()) {
            // Existing pending uploads predate the uploader UID column.
            jdbc.update("""
                    INSERT INTO upload_review_notifications (user_id,filename,status,reason)
                    SELECT uid,?,?,? FROM users WHERE username=?
                    """, file.filename(), decision, reason, file.uploader());
        }

        if ("rejected".equals(decision)) {
            // Keep the rejected row, so a leftover file can never be imported as approved by the startup scanner.
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    removeRejectedBinary(id, file.path());
                }
            });
        }
    }

    private void removeRejectedBinary(String id, String relative) {
        try {
            Path file = resourcesDir.resolve(relative).normalize();
            if (!file.startsWith(resourcesDir) || file.equals(resourcesDir)
                    || !Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    || !file.getParent().toRealPath().startsWith(resourcesDir.toRealPath())) return;
            Files.deleteIfExists(file);
        } catch (IOException | RuntimeException ex) {
            // The rejection and notification are committed. The tombstone keeps the binary private.
            log.warn("Could not clean up rejected upload {}", id, ex);
        }
    }

    private record PendingFile(String filename, String path, String category, String status,
                               String uploader, String uploaderUid) {}
}
