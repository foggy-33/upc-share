package cn.upcshare.downloadsite.controller;

import cn.upcshare.downloadsite.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/notifications")
public class NotificationController {
    private static final int PAGE_SIZE = 100;
    private final JdbcTemplate jdbc;
    private final AuthService auth;

    public NotificationController(JdbcTemplate jdbc, AuthService auth) {
        this.jdbc = jdbc;
        this.auth = auth;
    }

    @GetMapping
    ResponseEntity<Map<String, Object>> list(@RequestParam(defaultValue = "9223372036854775807") long before,
                             HttpServletRequest request) {
        String uid = auth.requireLogin(request).uid();
        var rows = jdbc.query("""
                SELECT id,filename,status,reason,created_at,is_read
                FROM upload_review_notifications
                WHERE user_id=? AND id<?
                ORDER BY id DESC
                LIMIT ?
                """, (rs, row) -> new Notification(rs.getLong("id"), rs.getString("filename"),
                rs.getString("status"), rs.getString("reason"), rs.getString("created_at"),
                rs.getBoolean("is_read")), uid, before, PAGE_SIZE + 1);
        Long unread = jdbc.queryForObject("""
                SELECT COUNT(*) FROM upload_review_notifications WHERE user_id=? AND is_read=0
                """, Long.class, uid);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("items", rows.size() > PAGE_SIZE ? rows.subList(0, PAGE_SIZE) : rows);
        result.put("unread_count", unread);
        result.put("next_before", rows.size() > PAGE_SIZE ? rows.get(PAGE_SIZE - 1).id() : null);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(result);
    }

    @PostMapping("/{id}/read")
    Map<String, Object> markRead(@PathVariable long id, HttpServletRequest request) {
        String uid = auth.requireLogin(request).uid();
        // Unknown or another user's IDs produce the same response as a repeated read.
        jdbc.update("UPDATE upload_review_notifications SET is_read=1 WHERE id=? AND user_id=?", id, uid);
        return Map.of("ok", true);
    }

    public record Notification(long id, String filename, String status, String reason, String created_at, boolean is_read) {}
}
