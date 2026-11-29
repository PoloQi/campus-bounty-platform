package com.campus.bounty.common;

import com.campus.bounty.config.JwtUtil;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class FileStorageServiceTest {
    private static final Path UPLOAD_DIR = Path.of(System.getProperty("java.io.tmpdir"),
            "campus-bounty-upload-test-" + UUID.randomUUID());

    @DynamicPropertySource
    static void uploadProperties(DynamicPropertyRegistry registry) {
        registry.add("app.upload-dir", UPLOAD_DIR::toString);
    }

    @LocalServerPort
    int port;
    @Autowired
    TestRestTemplate rest;
    @Autowired
    FileStorageService storageService;
    @Autowired
    UserService userService;
    @Autowired
    JwtUtil jwtUtil;

    @Test
    void stores_allowed_image_types_with_uuid_names() throws Exception {
        for (String extension : new String[]{"jpg", "jpeg", "png", "gif", "webp"}) {
            MockMultipartFile file = new MockMultipartFile(
                    "file", "picture." + extension, "image/" + extension, new byte[]{1, 2, 3});

            String storedPath = storageService.store(file);

            assertTrue(storedPath.matches("/uploads/[0-9a-f-]{36}\\." + extension));
            assertArrayEquals(new byte[]{1, 2, 3},
                    Files.readAllBytes(UPLOAD_DIR.resolve(storedPath.substring("/uploads/".length()))));
        }
    }

    @Test
    void rejects_disallowed_empty_and_oversized_files() {
        MockMultipartFile executable = new MockMultipartFile(
                "file", "virus.exe", "application/octet-stream", new byte[]{1});
        MockMultipartFile empty = new MockMultipartFile("file", "empty.png", "image/png", new byte[0]);
        MockMultipartFile oversized = new MockMultipartFile(
                "file", "large.png", "image/png", new byte[5 * 1024 * 1024 + 1]);

        assertThrows(BizException.class, () -> storageService.store(executable));
        assertThrows(BizException.class, () -> storageService.store(empty));
        assertThrows(BizException.class, () -> storageService.store(oversized));
    }

    @Test
    void stored_image_is_available_anonymously_over_http() {
        String storedPath = storageService.store(new MockMultipartFile(
                "file", "public.png", "image/png", new byte[]{4, 5, 6}));

        ResponseEntity<byte[]> response = rest.getForEntity(url(storedPath), byte[].class);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertArrayEquals(new byte[]{4, 5, 6}, response.getBody());
    }

    @Test
    void bundled_demo_evidence_is_still_served() {
        ResponseEntity<byte[]> response = rest.getForEntity(
                url("/uploads/demo-post-detail.svg"), byte[].class);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(MediaType.parseMediaType("image/svg+xml"), response.getHeaders().getContentType());
        assertTrue(response.getBody().length > 0);
    }

    @Test
    void unknown_upload_path_returns_404_in_local_mode() {
        // 多人协作「破图」的本质就是这个 404：路径来自共享库，文件却在别人机器上
        ResponseEntity<byte[]> response = rest.getForEntity(
                url("/uploads/00000000-0000-0000-0000-000000000000.png"), byte[].class);

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
    }

    @Test
    void authenticated_user_can_upload_image() {
        User user = userService.register("upload_http_user", "123456", "123456", "上传测试");
        ResponseEntity<Map> response = upload(user, new byte[]{7, 8, 9});

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(0, ((Number) response.getBody().get("code")).intValue());
        assertTrue(response.getBody().get("data").toString().matches("/uploads/[0-9a-f-]{36}\\.png"));
    }

    @Test
    void multipart_upload_accepts_five_megabytes_and_rejects_larger_files() {
        User user = userService.register("upload_size_user", "123456", "123456", "上传大小测试");
        int maxBytes = 5 * 1024 * 1024;

        ResponseEntity<Map> withinLimit = upload(user, new byte[maxBytes]);
        assertEquals(HttpStatus.OK, withinLimit.getStatusCode());
        assertEquals(0, ((Number) withinLimit.getBody().get("code")).intValue());

        ResponseEntity<Map> overLimit = upload(user, new byte[maxBytes + 1]);
        assertEquals(HttpStatus.CONTENT_TOO_LARGE, overLimit.getStatusCode());
        assertEquals(41300, ((Number) overLimit.getBody().get("code")).intValue());
        assertEquals("文件大小不能超过 5 MB", overLimit.getBody().get("message"));
    }

    @Test
    void attachment_upload_accepts_documents_and_rejects_executables() {
        User user = userService.register("upload_attachment_user", "123456", "123456", "附件上传");
        for (String filename : new String[]{"report.pdf", "notes.docx", "sheet.xlsx", "archive.zip"}) {
            ResponseEntity<Map> response = upload(user, new byte[]{1}, filename, "attachment");
            assertEquals(HttpStatus.OK, response.getStatusCode());
            assertEquals(0, ((Number) response.getBody().get("code")).intValue());
        }
        for (String filename : new String[]{"virus.exe", "page.html", "icon.svg"}) {
            ResponseEntity<Map> response = upload(user, new byte[]{1}, filename, "attachment");
            assertTrue(((Number) response.getBody().get("code")).intValue() != 0);
        }
    }

    @Test
    void image_upload_still_rejects_documents() {
        User user = userService.register("upload_image_only_user", "123456", "123456", "仅图片");
        ResponseEntity<Map> response = upload(user, new byte[]{1}, "report.pdf", null);

        assertTrue(((Number) response.getBody().get("code")).intValue() != 0);
    }

    private ResponseEntity<Map> upload(User user, byte[] bytes) {
        return upload(user, bytes, "avatar.png", null);
    }

    private ResponseEntity<Map> upload(User user, byte[] bytes, String filename, String kind) {
        ByteArrayResource file = new ByteArrayResource(bytes) {
            @Override
            public String getFilename() {
                return filename;
            }
        };
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("file", file);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        headers.setBearerAuth(jwtUtil.generate(user.getId(), user.getUsername()));
        String endpoint = "/api/community/upload" + (kind == null ? "" : "?kind=" + kind);

        return rest.postForEntity(url(endpoint),
                new HttpEntity<>(body, headers), Map.class);
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }
}
