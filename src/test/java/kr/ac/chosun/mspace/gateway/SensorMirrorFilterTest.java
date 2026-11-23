package kr.ac.chosun.mspace.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

/** 사본 필터가 장치 응답을 망치지 않는지: 꺼져 있을 때, climate가 꺼져 있을 때 */
class SensorMirrorFilterTest {

    @Test
    @DisplayName("CLIMATE_MIRROR_URL이 비면 아무것도 하지 않고 다음 필터로 넘긴다")
    void disabled() {
        var f = new SensorMirrorFilter(" ");
        var called = new AtomicBoolean();
        var ex = MockServerWebExchange.from(MockServerHttpRequest.post("/api/sensor-events").body("{}"));

        f.filter(ex, e -> { called.set(true); return Mono.empty(); }).block();

        assertThat(called).isTrue();
    }

    @Test
    @DisplayName("climate가 꺼져 있어도 장치가 받는 응답(core 200)은 그대로이고 예외가 나지 않는다")
    void climateDown() {
        var f = new SensorMirrorFilter("http://127.0.0.1:1/internal/sensor-events");
        var ex = MockServerWebExchange.from(MockServerHttpRequest.post("/api/sensor-events").body("{\"roomId\":1}"));

        assertThatCode(() -> f.filter(ex, e -> { e.getResponse().setStatusCode(HttpStatus.OK); return Mono.empty(); }).block())
                .doesNotThrowAnyException();
        assertThat(ex.getResponse().getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("본문이 비었거나 core가 2xx가 아니면 climate로 보내지 않고, 2xx면 보낸다")
    void onlyAcceptedBodies() throws Exception {
        var got = new java.util.concurrent.CopyOnWriteArrayList<String>();
        var climate = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        climate.createContext("/", x -> {
            got.add(new String(x.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            x.sendResponseHeaders(200, -1);
            x.close();
        });
        climate.start();
        try {
            var f = new SensorMirrorFilter("http://127.0.0.1:" + climate.getAddress().getPort() + "/internal/sensor-events");
            f.copy(null, HttpStatus.OK);
            f.copy(" ", HttpStatus.OK);
            f.copy("{\"a\":1}", HttpStatus.BAD_REQUEST);
            f.copy("{\"a\":2}", null);
            f.copy("{\"a\":3}", HttpStatus.ACCEPTED);
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(5)).until(() -> !got.isEmpty());
            Thread.sleep(300);
            assertThat(got).containsExactly("{\"a\":3}");
        } finally {
            climate.stop(0);
        }
    }
}
