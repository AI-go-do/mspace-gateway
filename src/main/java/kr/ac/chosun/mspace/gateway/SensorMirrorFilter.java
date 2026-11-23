package kr.ac.chosun.mspace.gateway;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 센서 값 사본: 장치가 보낸 {@code POST /api/sensor-events}를 core가 받아 주면(2xx) 같은 본문을 climate
 * {@code /internal/sensor-events}로도 보낸다(방 공기 판단, mspace-climate README "흐름").
 * <ul>
 *   <li>core가 거절하면(장치 토큰 틀림 등) 보내지 않는다. 확인은 core 몫이라 climate는 core가 받은 값만 믿는다</li>
 *   <li>장치 토큰(Authorization)은 넘기지 않는다. climate는 안쪽 주소라 밖에서 닿지 않는다</li>
 *   <li>climate가 꺼져 있거나 느려도 장치가 받는 core 응답은 그대로다(따로 보내고 기다리지 않음)</li>
 *   <li>{@code CLIMATE_MIRROR_URL}이 비면 꺼진다</li>
 * </ul>
 */
@Component
class SensorMirrorFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(SensorMirrorFilter.class);
    static final String PATH = "/api/sensor-events";
    static final Duration TIMEOUT = Duration.ofSeconds(3);

    private final URI mirror;
    private final WebClient http;

    SensorMirrorFilter(@Value("${mspace.climate.mirror-url:}") String mirrorUrl) {
        this.mirror = mirrorUrl == null || mirrorUrl.isBlank() ? null : URI.create(mirrorUrl.trim());
        this.http = WebClient.create();
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        var req = exchange.getRequest();
        if (mirror == null || req.getMethod() != HttpMethod.POST || !PATH.equals(req.getPath().value())) {
            return chain.filter(exchange);
        }
        return ServerWebExchangeUtils.cacheRequestBodyAndRequest(exchange, cached -> {
            DataBuffer buf = exchange.getAttribute(ServerWebExchangeUtils.CACHED_REQUEST_BODY_ATTR);
            String body = buf == null ? null : buf.toString(buf.readPosition(), buf.readableByteCount(), StandardCharsets.UTF_8);
            return chain.filter(exchange.mutate().request(cached).build())
                    .then(Mono.fromRunnable(() -> copy(body, exchange.getResponse().getStatusCode())));
        });
    }

    /** core가 받아 준 값만 climate로. 기다리지 않고 보내며, 실패는 로그만(방 번호·본문은 남기지 않음) */
    void copy(String body, HttpStatusCode status) {
        if (body == null || body.isBlank() || status == null || !status.is2xxSuccessful()) {
            return;
        }
        http.post().uri(mirror).contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                .retrieve().toBodilessEntity()
                .timeout(TIMEOUT)
                .subscribe(ok -> { }, e -> log.warn("climate 센서 사본 실패: {}", e.getClass().getSimpleName()));
    }

    /** 다른 필터(라우팅)보다 먼저 본문을 붙잡는다 */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }
}
