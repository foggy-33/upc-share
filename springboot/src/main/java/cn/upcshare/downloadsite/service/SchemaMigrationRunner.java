package cn.upcshare.downloadsite.service;

import org.springframework.boot.CommandLineRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SchemaMigrationRunner implements CommandLineRunner {
    // JdbcTemplate 是本项目操作数据库的核心入口，启动迁移、补字段、补索引都通过它执行 SQL。
    private final JdbcTemplate jdbc;

    public SchemaMigrationRunner(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(String... args) {
        // 应用启动后先确保可动态维护的表存在，再补齐旧数据库中可能缺失的字段。
        ensureForumSectionsTable();
        ensureUploadReviewSchema();
        addColumnIfMissing("files", "rewarded_download_count", "BIGINT NOT NULL DEFAULT 0");
        addColumnIfMissing("course_reviews", "is_anonymous", "TINYINT NOT NULL DEFAULT 0");

        addColumnIfMissing("users", "avatar_path", "VARCHAR(255) NOT NULL DEFAULT ''");
        addColumnIfMissing("users", "user_level", "VARCHAR(32) NOT NULL DEFAULT 'auto'");
        addColumnIfMissing("users", "last_ip", "VARCHAR(64) NOT NULL DEFAULT ''");
        addColumnIfMissing("users", "is_active", "TINYINT NOT NULL DEFAULT 1");
        addColumnIfMissing("users", "is_admin", "TINYINT NOT NULL DEFAULT 0");
        addColumnIfMissing("users", "points", "DECIMAL(10,1) NOT NULL DEFAULT 0.0");
        addColumnIfMissing("users", "is_blacklisted", "TINYINT NOT NULL DEFAULT 0");
        addColumnIfMissing("users", "blacklist_reason", "VARCHAR(255) NOT NULL DEFAULT ''");
        addColumnIfMissing("users", "is_sensitive", "TINYINT NOT NULL DEFAULT 0");
        addColumnIfMissing("users", "matched_words", "VARCHAR(255) NOT NULL DEFAULT ''");
        addColumnIfMissing("users", "sensitive_source_type", "VARCHAR(64) NOT NULL DEFAULT ''");
        addColumnIfMissing("forum_comments", "parent_comment_id", "BIGINT DEFAULT NULL");
        addIndexIfMissing("forum_comments", "idx_forum_comments_parent",
                "CREATE INDEX idx_forum_comments_parent ON forum_comments(parent_comment_id, created_at)");
        ensureContentAdminTables();
        addColumnIfMissing("content_admin_groups", "log_categories", "TEXT");
        addColumnIfMissing("content_admin_groups", "album_categories", "TEXT");
        addColumnIfMissing("content_admin_groups", "user_groups", "TEXT");
        addColumnIfMissing("content_admin_groups", "can_modify_user", "TINYINT DEFAULT 0");
        addColumnIfMissing("content_admin_groups", "can_enter_user_backend", "TINYINT DEFAULT 0");
        addColumnIfMissing("content_admin_groups", "can_modify_user_group", "TINYINT DEFAULT 0");
        addColumnIfMissing("content_admin_groups", "can_manage_user_template", "TINYINT DEFAULT 0");
        addColumnIfMissing("content_admin_groups", "can_manage_forum_sections", "TINYINT DEFAULT 0");
        addColumnIfMissing("content_admin_groups", "can_publish_site_notice", "TINYINT DEFAULT 0");

        addColumnIfMissing("site_settings", "updated_at",
                "DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP");
        jdbc.update("""
                ALTER TABLE site_settings
                MODIFY COLUMN updated_at DATETIME NOT NULL
                DEFAULT CURRENT_TIMESTAMP
                ON UPDATE CURRENT_TIMESTAMP
                """);
        jdbc.update("""
                INSERT IGNORE INTO site_settings (`key`,value,updated_at)
                VALUES ('notice_text','Welcome to upcshare.',NOW())
                """);
    }

    private void ensureUploadReviewSchema() {
        addColumnIfMissing("files", "uploader_uid", "VARCHAR(6) DEFAULT NULL");
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS upload_review_notifications (
                  id BIGINT PRIMARY KEY AUTO_INCREMENT,
                  user_id VARCHAR(6) NOT NULL,
                  filename VARCHAR(512) NOT NULL,
                  status VARCHAR(16) NOT NULL,
                  reason VARCHAR(500) NOT NULL DEFAULT '',
                  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                  is_read TINYINT NOT NULL DEFAULT 0,
                  INDEX idx_review_notifications_user_id (user_id,id),
                  INDEX idx_review_notifications_unread (user_id,is_read)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
                """);
    }

    private void ensureForumSectionsTable() {
        // 论坛板块独立存放在 forum_sections 表中，帖子表保存板块名称用于筛选和展示。
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS forum_sections (
                  id BIGINT PRIMARY KEY AUTO_INCREMENT,
                  name VARCHAR(64) NOT NULL UNIQUE,
                  min_level VARCHAR(32) NOT NULL DEFAULT 'gray',
                  sort_order INT NOT NULL DEFAULT 0,
                  is_active TINYINT NOT NULL DEFAULT 1,
                  created_at VARCHAR(64) NOT NULL,
                  INDEX idx_forum_sections_active_order (is_active, sort_order, id),
                  INDEX idx_forum_sections_level (min_level)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
                """);
        seedForumSection("前沿快讯", "gray", 10);
        seedForumSection("资源分享", "gray", 20);
        seedForumSection("求助", "gray", 30);
        seedForumSection("灌水区", "gray", 40);
        jdbc.update("""
                INSERT IGNORE INTO forum_sections (name,min_level,sort_order,is_active,created_at)
                SELECT DISTINCT section,'gray',100,1,NOW()
                FROM forum_posts
                WHERE section IS NOT NULL AND section<>''
                """);
    }

    private void seedForumSection(String name, String minLevel, int sortOrder) {
        jdbc.update("""
                INSERT IGNORE INTO forum_sections (name,min_level,sort_order,is_active,created_at)
                VALUES (?,?,?,?,NOW())
                """, name, minLevel, sortOrder, 1);
    }

    private void ensureContentAdminTables() {
        // 内容管理员的分组和成员关系也由数据库维护，用于控制后台可见模块和操作权限。
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS content_admin_groups (
                  id BIGINT PRIMARY KEY AUTO_INCREMENT,
                  group_name VARCHAR(64) NOT NULL UNIQUE,
                  log_categories TEXT,
                  album_categories TEXT,
                  user_groups TEXT,
                  can_modify_user TINYINT DEFAULT 0,
                  can_enter_user_backend TINYINT DEFAULT 0,
                  can_modify_user_group TINYINT DEFAULT 0,
                  can_manage_user_template TINYINT DEFAULT 0,
                  can_manage_forum_sections TINYINT DEFAULT 0,
                  can_publish_site_notice TINYINT DEFAULT 0,
                  created_at VARCHAR(64) NOT NULL
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS content_admin_members (
                  user_id VARCHAR(64) PRIMARY KEY,
                  group_id BIGINT NOT NULL,
                  created_at VARCHAR(64) NOT NULL,
                  INDEX idx_content_admin_group (group_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
                """);
    }

    private void addColumnIfMissing(String table, String column, String definition) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM information_schema.columns
                WHERE table_schema=DATABASE() AND table_name=? AND column_name=?
                """, Integer.class, table, column);
        if (count != null && count > 0) return;
        jdbc.execute("ALTER TABLE `" + table + "` ADD COLUMN `" + column + "` " + definition);
    }

    private void addIndexIfMissing(String table, String index, String ddl) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM information_schema.statistics
                WHERE table_schema=DATABASE() AND table_name=? AND index_name=?
                """, Integer.class, table, index);
        if (count != null && count > 0) return;
        jdbc.execute(ddl);
    }
}
