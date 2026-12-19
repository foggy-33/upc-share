package cn.upcshare.downloadsite.controller;

import cn.upcshare.downloadsite.config.AppProperties;
import cn.upcshare.downloadsite.service.AuthService;
import cn.upcshare.downloadsite.service.PointService;
import cn.upcshare.downloadsite.service.UserLevelService;
import cn.upcshare.downloadsite.support.ApiException;
import cn.upcshare.downloadsite.support.Formatters;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.FileSystemResource;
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
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

@RestController
@RequestMapping("/api")
public class FileController {
    private static final Set<String> ALLOWED = Set.of(
            ".pdf", ".doc", ".docx", ".zip", ".rar", ".7z", ".tar", ".gz",
            ".ppt", ".pptx", ".xls", ".xlsx", ".txt", ".md", ".csv"
    );
    private static final long DAILY_BYTES = 80L * 1024 * 1024;
    private static final long DAILY_COUNT = 20;

    // 文件、分类、下载日志等数据都通过 JdbcTemplate 直接读写 MySQL。
    private final JdbcTemplate jdbc;
    private final AuthService auth;
    private final UserLevelService levels;
    private final PointService points;
    private final Path resourcesDir;
    private final String nodeName;

    public FileController(JdbcTemplate jdbc, AuthService auth, UserLevelService levels, PointService points, AppProperties props) {
        this.jdbc = jdbc;
        this.auth = auth;
        this.levels = levels;
        this.points = points;
        this.resourcesDir = Paths.get(props.getResourcesDir()).toAbsolutePath().normalize();
        this.nodeName = props.getNodeName();
    }

    // 首页资料列表和搜索接口：从 files 表查询已审核资料，支持关键词、学科、目录、扩展名筛选。
    @GetMapping("/files")
    Map<String, Object> files(@RequestParam Optional<String> q,
                              @RequestParam Optional<String> category,
                              @RequestParam Optional<String> sub_category,
                              @RequestParam Optional<String> ext,
                              @RequestParam(defaultValue = "1") int page,
                              @RequestParam(defaultValue = "20") int size) {
        page = Math.max(1, page);
        size = Math.min(100, Math.max(1, size));
        List<Object> params = new ArrayList<>();
        List<String> conditions = new ArrayList<>(List.of("status = 'approved'"));
        q.filter(s -> !s.isBlank()).ifPresent(s -> {
            conditions.add("(original_name LIKE ? OR description LIKE ? OR category LIKE ?)");
            params.add("%" + s + "%");
            params.add("%" + s + "%");
            params.add("%" + s + "%");
        });
        category.filter(s -> !s.isBlank()).ifPresent(s -> {
            conditions.add("category = ?");
            params.add(s);
        });
        sub_category.ifPresent(s -> {
            conditions.add("sub_category = ?");
            params.add(s);
        });
        ext.filter(s -> !s.isBlank()).ifPresent(s -> {
            conditions.add("extension = ?");
            params.add(s.startsWith(".") ? s : "." + s);
        });

        // 只查询已审核通过的资料，并根据搜索词、学科、子分类、扩展名拼接筛选条件。
        String where = " WHERE " + String.join(" AND ", conditions);
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM files" + where, Long.class, params.toArray());
        List<Object> listParams = new ArrayList<>(params);
        listParams.add(size);
        listParams.add((page - 1) * size);
        var rows = jdbc.queryForList(
                "SELECT * FROM files" + where + " ORDER BY category, sub_category, original_name LIMIT ? OFFSET ?",
                listParams.toArray()
        );
        return pageResult(total, page, size, rows.stream().map(Formatters::fileDto).toList());
    }

    // 首页“全部学科”接口：按 files.category 聚合文件数量、总大小和扩展名分布。
    @GetMapping("/subjects")
    List<Map<String, Object>> subjects() {
        var rows = jdbc.queryForList("""
                SELECT category, COUNT(*) file_count, COALESCE(SUM(file_size),0) total_size
                FROM files
                WHERE category != '' AND status='approved'
                GROUP BY category
                ORDER BY category
                """);
        List<Map<String, Object>> result = new ArrayList<>();
        for (var row : rows) {
            var exts = jdbc.queryForList(
                    "SELECT extension, COUNT(*) cnt FROM files WHERE category=? AND status='approved' GROUP BY extension",
                    row.get("category")
            );
            Map<String, Object> extMap = new LinkedHashMap<>();
            for (var e : exts) extMap.put(String.valueOf(e.get("extension")), e.get("cnt"));
            result.add(Map.of(
                    "name", row.get("category"),
                    "file_count", row.get("file_count"),
                    "total_size", Formatters.size(((Number) row.get("total_size")).longValue()),
                    "extensions", extMap
            ));
        }
        return result;
    }

    // 学科目录接口：按 files.sub_category 统计某个学科下的二级目录和根目录文件数。
    @GetMapping("/subjects/{subject}/folders")
    Map<String, Object> folders(@PathVariable String subject) {
        var folders = jdbc.queryForList("""
                SELECT sub_category path, COUNT(*) file_count
                FROM files
                WHERE category=? AND sub_category!='' AND status='approved'
                GROUP BY sub_category
                ORDER BY sub_category
                """, subject);
        long root = jdbc.queryForObject(
                "SELECT COUNT(*) FROM files WHERE category=? AND sub_category='' AND status='approved'",
                Long.class,
                subject
        );
        return Map.of("subject", subject, "root_file_count", root, "folders", folders);
    }

    // 首页总览统计接口：从 files 表聚合总文件数、总大小、总下载量和学科数。
    @GetMapping("/stats")
    Map<String, Object> stats() {
        // 首页顶部统计直接从 files 表聚合：文件数、总大小、下载次数和学科数。
        var r = jdbc.queryForMap("""
                SELECT COUNT(*) total_files,
                       COALESCE(SUM(file_size),0) total_size,
                       COALESCE(SUM(download_count),0) total_downloads,
                       COALESCE(SUM(file_size * download_count),0) total_download_size_bytes,
                       COUNT(DISTINCT category) subject_count
                FROM files
                WHERE status='approved'
                """);
        double gb = ((Number) r.get("total_download_size_bytes")).doubleValue() / Math.pow(1024, 3);
        return Map.of(
                "total_files", r.get("total_files"),
                "total_size", Formatters.size(((Number) r.get("total_size")).longValue()),
                "total_downloads", r.get("total_downloads"),
                "total_download_size_gb", String.format("%.2f GB", gb),
                "subject_count", r.get("subject_count")
        );
    }

    // 热门下载接口：按 files.download_count 排序，返回首页热门资料卡片。
    @GetMapping("/popular-files")
    List<Map<String, Object>> popularFiles(@RequestParam(defaultValue = "6") int limit) {
        limit = Math.min(20, Math.max(1, limit));
        var rows = jdbc.queryForList("""
                SELECT *
                FROM files
                WHERE status='approved'
                ORDER BY download_count DESC, created_at DESC
                LIMIT ?
                """, limit);
        return rows.stream().map(Formatters::fileDto).toList();
    }

    // 上传页和内容管理员权限配置使用的一级分类列表，来自 files.category 去重。
    @GetMapping("/categories")
    List<String> categories() {
        return jdbc.queryForList("SELECT DISTINCT category FROM files WHERE category != '' ORDER BY category", String.class);
    }

    // 上传页和筛选控件使用的二级分类列表，来自 files.sub_category 去重。
    @GetMapping("/subcategories")
    List<String> subcategories() {
        return jdbc.queryForList("SELECT DISTINCT sub_category FROM files WHERE sub_category != '' ORDER BY sub_category", String.class);
    }

    // 首页公告接口：读取 site_settings 中 key=notice_text 的站点公告。
    @GetMapping("/notice")
    Map<String, Object> notice() {
        var rows = jdbc.queryForList("SELECT value FROM site_settings WHERE `key`='notice_text' LIMIT 1");
        if (rows.isEmpty()) return Map.of("text", "");
        var row = rows.get(0);
        return Map.of("text", row.get("value"));
    }

    // 资料上传接口：保存文件到资源目录，并向 files 表插入 pending 状态的待审核记录。
    @PostMapping("/upload")
    Map<String, Object> upload(@RequestParam MultipartFile file,
                               @RequestParam(defaultValue = "") String description,
                               @RequestParam(defaultValue = "uncategorized") String category,
                               @RequestParam(defaultValue = "") String sub_category,
                               HttpServletRequest request) throws Exception {
        var user = auth.requireLogin(request);
        String name = Paths.get(Objects.requireNonNull(file.getOriginalFilename())).getFileName().toString();
        if (name.isBlank() || name.contains("..") || name.matches(".*[<>:\"|?*\\x00-\\x1f].*")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid file name");
        }
        String ext = extension(name);
        if (!ALLOWED.contains(ext)) throw new ApiException(HttpStatus.BAD_REQUEST, "Unsupported file type");

        String safeCategory = category.isBlank() ? "uncategorized" : category;
        Path dir = resourcesDir.resolve(safeCategory).resolve(sub_category).normalize();
        if (!dir.startsWith(resourcesDir)) throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid directory");
        Files.createDirectories(dir);

        Path target = uniquePath(dir.resolve(name));
        file.transferTo(target);
        String rel = resourcesDir.relativize(target).toString().replace("\\", "/");
        String id = md5(rel);
        jdbc.update("""
                INSERT INTO files
                (id,file_path,original_name,extension,file_size,description,category,sub_category,created_at,download_count,status,uploader,uploader_uid)
                VALUES (?,?,?,?,?,?,?,?,?,0,'pending',?,?)
                """, id, rel, target.getFileName().toString(), ext, Files.size(target), description,
                safeCategory, sub_category, LocalDateTime.now().toString(), user.username(), user.uid());
        var pointSummary = points.rewardUpload(user.uid());
        return Map.of(
                "message", "上传成功，等待审核",
                "id", id,
                "filename", target.getFileName().toString(),
                "points", pointSummary.get("points")
        );
    }

    // 资料下载接口：校验登录和审核状态，检查每日限额，写入 download_log 并返回文件流。
    @GetMapping("/download/{id}")
    ResponseEntity<FileSystemResource> download(@PathVariable String id, HttpServletRequest request) throws IOException {
        var user = auth.requireLogin(request);
        // 下载前先查文件记录，数据库中的审核状态决定普通用户是否允许下载。
        var rows = jdbc.queryForList("SELECT * FROM files WHERE id=?", id);
        if (rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND, "File not found");
        var row = rows.get(0);
        if (!"approved".equals(row.get("status")) && !user.admin()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "File is not approved");
        }

        long fileSize = ((Number) row.get("file_size")).longValue();
        if (!hasUnlimitedCampusDownload(user)) {
            // 根据 download_log 统计当天下载次数和流量，用于实现每日限额。
            var daily = jdbc.queryForMap("""
                    SELECT COALESCE(SUM(file_size),0) total_size, COUNT(*) total_count
                    FROM download_log
                    WHERE user_id=? AND downloaded_at >= ?
                    """, user.uid(), LocalDate.now().toString());
            if (((Number) daily.get("total_count")).longValue() >= DAILY_COUNT) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "Daily download count limit reached");
            }
            if (((Number) daily.get("total_size")).longValue() + fileSize > DAILY_BYTES) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "Daily download traffic limit reached");
            }
        }

        Path path = resourcesDir.resolve(String.valueOf(row.get("file_path"))).normalize();
        if (!path.startsWith(resourcesDir) || !Files.exists(path)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "File is missing on disk");
        }

        // 下载成功后同时维护文件下载次数和下载日志，后续首页统计、个人主页统计都依赖这些数据。
        points.recordDownload(user.uid(), id, fileSize, nodeName);

        String filename = URLEncoder.encode(String.valueOf(row.get("original_name")), StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + filename)
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .contentLength(Files.size(path))
                .body(new FileSystemResource(path));
    }

    static Map<String, Object> pageResult(long total, int page, int size, Object items) {
        return Map.of(
                "total", total,
                "page", page,
                "size", size,
                "pages", total == 0 ? 0 : (total + size - 1) / size,
                "items", items
        );
    }

    public static String extension(String name) {
        int i = name.lastIndexOf('.');
        return i >= 0 ? name.substring(i).toLowerCase() : "";
    }

    public static String md5(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] b = md.digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder();
        for (byte x : b) out.append(String.format("%02x", x));
        return out.toString();
    }

    private Path uniquePath(Path p) throws Exception {
        if (availableUploadPath(p)) return p;
        String n = p.getFileName().toString();
        String ext = extension(n);
        String stem = ext.isEmpty() ? n : n.substring(0, n.length() - ext.length());
        for (int i = 1; ; i++) {
            Path c = p.resolveSibling(stem + "_" + i + ext);
            if (availableUploadPath(c)) return c;
        }
    }

    private boolean availableUploadPath(Path path) throws Exception {
        if (Files.exists(path)) return false;
        String relative = resourcesDir.relativize(path).toString().replace("\\", "/");
        Boolean exists = jdbc.query("SELECT id FROM files WHERE id=?", rs -> { return rs.next(); }, md5(relative));
        return Boolean.FALSE.equals(exists);
    }

    private boolean hasUnlimitedCampusDownload(cn.upcshare.downloadsite.support.CurrentUser user) {
        if (!"campus".equalsIgnoreCase(nodeName)) return false;
        String configuredLevel = jdbc.query("""
                SELECT user_level
                FROM users
                WHERE uid=?
                LIMIT 1
                """, rs -> rs.next() ? rs.getString("user_level") : "auto", user.uid());
        String level = levels.effectiveLevel(user.uid(), user.username(), user.admin(), configuredLevel);
        return Set.of("green", "yellow", "orange", "admin").contains(level);
    }
}
