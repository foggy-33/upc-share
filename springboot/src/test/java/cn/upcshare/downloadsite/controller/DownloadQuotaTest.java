package cn.upcshare.downloadsite.controller;

import cn.upcshare.downloadsite.config.AppProperties;
import cn.upcshare.downloadsite.service.AuthService;
import cn.upcshare.downloadsite.service.PointService;
import cn.upcshare.downloadsite.support.ApiException;
import cn.upcshare.downloadsite.support.CurrentUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DownloadQuotaTest {
    @TempDir Path dir;

    @Test
    void dailyCountAndTrafficAreNotCappedButAccessStillRequiresLoginAndApproval() throws Exception {
        var jdbc = mock(JdbcTemplate.class);
        var auth = mock(AuthService.class);
        var points = mock(PointService.class);
        var props = mock(AppProperties.class);
        var req = new MockHttpServletRequest();
        long size = 81L * 1024 * 1024;
        when(props.getResourcesDir()).thenReturn(dir.toString());
        when(props.getNodeName()).thenReturn("cloud");
        when(auth.requireLogin(req)).thenReturn(new CurrentUser("000001", "reader", false));
        when(jdbc.queryForList("SELECT * FROM files WHERE id=?", "approved"))
                .thenReturn(List.of(Map.of("file_path", "notes.txt", "original_name", "notes.txt",
                        "file_size", size, "status", "approved")));
        when(jdbc.queryForList("SELECT * FROM files WHERE id=?", "pending"))
                .thenReturn(List.of(Map.of("status", "pending")));
        Files.writeString(dir.resolve("notes.txt"), "small fixture; database metadata simulates a large download");
        var controller = new FileController(jdbc, auth, points, props);

        for (int i = 0; i < 21; i++) {
            assertEquals(HttpStatus.OK, controller.download("approved", req).getStatusCode());
        }
        verify(points, times(21)).recordDownload("000001", "approved", size, "cloud");
        verify(jdbc, times(21)).queryForList("SELECT * FROM files WHERE id=?", "approved");
        verifyNoMoreInteractions(jdbc);
        var rejected = assertThrows(ApiException.class, () -> controller.download("pending", req));
        assertEquals(HttpStatus.FORBIDDEN, rejected.getStatus());

        var guest = new MockHttpServletRequest();
        int checksBeforeGuest = mockingDetails(jdbc).getInvocations().size();
        when(auth.requireLogin(guest)).thenThrow(new ApiException(HttpStatus.UNAUTHORIZED, "Login required"));
        var unauthorized = assertThrows(ApiException.class, () -> controller.download("approved", guest));
        assertEquals(HttpStatus.UNAUTHORIZED, unauthorized.getStatus());
        assertEquals(checksBeforeGuest, mockingDetails(jdbc).getInvocations().size());
        verifyNoMoreInteractions(points);
    }
}
