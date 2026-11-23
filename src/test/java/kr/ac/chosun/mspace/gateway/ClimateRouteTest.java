package kr.ac.chosun.mspace.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 방 공기(climate) 길과 센서 값 사본. 진짜 게이트웨이 + 가짜 core·climate.
 * 가짜 core는 장치 토큰이 "bad-device"면 401, 아니면 200 STORED. 가짜 climate는 받은 요청을 적어 둔다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ClimateRouteTest {

    static final String SECRET = "test-secret-test-secret-test-secret-0123456789";

    record Got(String method, String path, String auth, String body) {
    }

    static final List<Got> CLIMATE_GOT = new CopyOnWriteArrayList<>();
    static final HttpServer CORE = server((ex, body) -> {
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        return "Bearer bad-device".equals(auth) ? 401 : 200;
    }, "core");
    static final HttpServer CLIMATE = server((ex, body) -> {
        CLIMATE_GOT.add(new Got(ex.getRequestMethod(), ex.getRequestURI().getPath(),
                ex.getRequestHeaders().getFirst("Authorization"), body));
        return 200;
    }, "climate");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("mspace.jwt.secret", () -> SECRET);
        r.add("management.server.port", () -> "0");
        r.add("CORE_URI", () -> "http://127.0.0.1:" + CORE.getAddress().getPort());
        r.add("AGENT_URI", () -> "http://127.0.0.1:1");
        r.add("WEB_URI", () -> "http://127.0.0.1:1");
        r.add("CLIMATE_URI", () -> "http://127.0.0.1:" + CLIMATE.getAddress().getPort());
        r.add("CLIMATE_MIRROR_URL", () -> "http://127.0.0.1:" + CLIMATE.getAddress().getPort() + "/internal/sensor-events");
    }

    @AfterAll
    static void stop() {
        CORE.stop(0);
        CLIMATE.stop(0);
    }

    @BeforeEach
    void clear() {
        CLIMATE_GOT.clear();
    }

    @Value("${local.server.port}")
    int port;

    final HttpClient http = HttpClient.newHttpClient();

    static final String READING = """
            {"eventId":"e-1","roomId":3,"deviceId":"sensor-3","kind":"CO2","ppm":820,"temperatureC":24.1,"humidityPct":45.0,"observedAt":"2026-11-12T14:00:00+09:00"}""";

    @Test
    @DisplayName("/api/climate/**는 로그인하면 climate로 바로 가고(core를 거치지 않음), 토큰이 없으면 401")
    void climateRoute() throws Exception {
        HttpResponse<String> ok = send("GET", "/api/climate/rooms", "Bearer " + GatewayRoutingAndAuthTest.token(SECRET, "mspace-core",
                Instant.now().plusSeconds(600)), null);
        assertThat(ok.statusCode()).isEqualTo(200);
        assertThat(ok.body()).isEqualTo("climate");
        assertThat(CLIMATE_GOT).extracting(Got::path).containsExactly("/api/climate/rooms");

        assertThat(send("GET", "/api/climate/rooms", null, null).statusCode()).isEqualTo(401);
        assertThat(CLIMATE_GOT).hasSize(1);
    }

    @Test
    @DisplayName("core가 받아 준 센서 값(200)은 같은 본문을 climate /internal/sensor-events로도 보낸다. 장치 토큰은 넘기지 않는다")
    void mirrorAccepted() throws Exception {
        HttpResponse<String> res = send("POST", "/api/sensor-events", "Bearer device-token", READING);

        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.body()).isEqualTo("core");
        Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> !CLIMATE_GOT.isEmpty());
        Got g = CLIMATE_GOT.get(0);
        assertThat(g.method()).isEqualTo("POST");
        assertThat(g.path()).isEqualTo("/internal/sensor-events");
        assertThat(g.body()).isEqualTo(READING);
        assertThat(g.auth()).isNull();
    }

    @Test
    @DisplayName("core가 거절한 값(장치 토큰 틀림 401)은 climate로 보내지 않는다")
    void noMirrorWhenRejected() throws Exception {
        HttpResponse<String> res = send("POST", "/api/sensor-events", "Bearer bad-device", READING);

        assertThat(res.statusCode()).isEqualTo(401);
        Thread.sleep(500);
        assertThat(CLIMATE_GOT).isEmpty();
    }

    @Test
    @DisplayName("다른 경로(입실 확인)나 GET은 사본을 보내지 않는다")
    void onlySensorEvents() throws Exception {
        send("POST", "/api/access/verify", "Bearer device-token", "{\"roomId\":3}");
        Thread.sleep(500);
        assertThat(CLIMATE_GOT).isEmpty();
    }

    private HttpResponse<String> send(String method, String path, String auth, String body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) {
            b.header("Content-Type", "application/json");
        }
        if (auth != null) {
            b.header("Authorization", auth);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    interface Handler {
        int status(com.sun.net.httpserver.HttpExchange ex, String body) throws IOException;
    }

    static HttpServer server(Handler h, String name) {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            s.createContext("/", ex -> {
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                int status = h.status(ex, body);
                byte[] out = name.getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(status, out.length);
                ex.getResponseBody().write(out);
                ex.close();
            });
            s.start();
            return s;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
