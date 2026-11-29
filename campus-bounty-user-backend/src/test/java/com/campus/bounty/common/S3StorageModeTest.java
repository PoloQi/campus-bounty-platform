package com.campus.bounty.common;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用 JDK 自带 HttpServer 冒充 S3，验证 {@code app.storage.mode=s3} 的完整链路：
 * 上传 → 以 path-style 写入桶 → {@code /uploads/**} 302 到桶地址。
 * 不依赖任何云端账号，CI 里也能跑。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class S3StorageModeTest {
    private static final String BUCKET = "test-bucket";
    private static final Map<String, byte[]> OBJECTS = new ConcurrentHashMap<>();
    private static final Map<String, String> CONTENT_TYPES = new ConcurrentHashMap<>();
    private static final HttpServer FAKE_S3 = startFakeS3();

    private static HttpServer startFakeS3() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", S3StorageModeTest::handle);
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException("无法启动假 S3 服务", e);
        }
    }

    private static void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if ("PUT".equals(exchange.getRequestMethod())) {
            OBJECTS.put(path, exchange.getRequestBody().readAllBytes());
            CONTENT_TYPES.put(path, exchange.getRequestHeaders().getFirst("Content-Type"));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
            return;
        }
        byte[] data = OBJECTS.get(path);
        exchange.sendResponseHeaders(data == null ? 404 : 200, data == null ? -1 : data.length);
        if (data != null) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(data);
            }
        }
        exchange.close();
    }

    @DynamicPropertySource
    static void storageProperties(DynamicPropertyRegistry registry) {
        String endpoint = "http://127.0.0.1:" + FAKE_S3.getAddress().getPort();
        registry.add("app.storage.mode", () -> "s3");
        registry.add("app.storage.endpoint", () -> endpoint);
        registry.add("app.storage.region", () -> "us-east-1");
        registry.add("app.storage.bucket", () -> BUCKET);
        registry.add("app.storage.access-key", () -> "test-access-key");
        registry.add("app.storage.secret-key", () -> "test-secret-key");
        registry.add("app.storage.public-base-url", () -> endpoint + "/" + BUCKET);
    }

    @LocalServerPort
    int port;
    @Autowired
    TestRestTemplate rest;
    @Autowired
    FileStorageService storageService;

    @Test
    void upload_writes_object_into_bucket_and_redirects_on_read() throws Exception {
        byte[] content = new byte[]{9, 8, 7};
        String storedPath = storageService.store(new MockMultipartFile(
                "file", "evidence.png", "image/png", content));

        assertTrue(storedPath.matches("/uploads/[0-9a-f-]{36}\\.png"), storedPath);
        String objectPath = "/" + BUCKET + "/uploads/" + storedPath.substring("/uploads/".length());
        assertArrayEquals(content, OBJECTS.get(objectPath), "对象未按 path-style 写入桶");
        assertEquals("image/png", CONTENT_TYPES.get(objectPath), "Content-Type 未随对象写入");

        // TestRestTemplate 会自动跟随跳转，这里用原始连接确认后端确实返回 302 而不是自己转发字节
        HttpURLConnection direct = (HttpURLConnection) URI.create(url(storedPath)).toURL().openConnection();
        direct.setInstanceFollowRedirects(false);
        direct.setRequestMethod("GET");
        assertEquals(HttpStatus.FOUND.value(), direct.getResponseCode());
        String location = direct.getHeaderField("Location");
        direct.disconnect();

        String expectedLocation = "http://127.0.0.1:" + FAKE_S3.getAddress().getPort() + objectPath;
        assertEquals(expectedLocation, location);

        // 跟随跳转后拿到的必须是与上传时一致的字节
        ResponseEntity<byte[]> image = rest.getForEntity(location, byte[].class);
        assertEquals(HttpStatus.OK, image.getStatusCode());
        assertArrayEquals(content, image.getBody());
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }
}
