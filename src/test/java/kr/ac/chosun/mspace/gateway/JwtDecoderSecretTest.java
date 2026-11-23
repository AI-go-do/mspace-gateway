package kr.ac.chosun.mspace.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** JWT_SECRET이 없거나 짧으면 게이트웨이가 아예 켜지지 않아야 한다 (약한 키로 서명 확인을 하지 않게). */
class JwtDecoderSecretTest {

    private final SecurityConfig config = new SecurityConfig();

    @Test
    @DisplayName("JWT_SECRET이 비어 있으면 켜지지 않는다")
    void missingSecretFails() {
        assertThatThrownBy(() -> config.jwtDecoder(new GatewayJwtProperties(null, "mspace-core")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET");
    }

    @Test
    @DisplayName("31바이트는 거절, 32바이트부터 받는다 (HS256 최소 길이)")
    void secretLengthBoundary() {
        assertThatThrownBy(() -> config.jwtDecoder(new GatewayJwtProperties("a".repeat(31), "mspace-core")))
                .isInstanceOf(IllegalStateException.class);
        assertThat(config.jwtDecoder(new GatewayJwtProperties("a".repeat(32), "mspace-core"))).isNotNull();
    }

    @Test
    @DisplayName("길이는 글자 수가 아니라 UTF-8 바이트로 센다 (한글 11자 = 33바이트면 통과)")
    void secretCountedInBytes() {
        assertThat(config.jwtDecoder(new GatewayJwtProperties("가".repeat(11), "mspace-core"))).isNotNull();
        assertThatThrownBy(() -> config.jwtDecoder(new GatewayJwtProperties("가".repeat(10), "mspace-core")))
                .isInstanceOf(IllegalStateException.class);
    }
}
