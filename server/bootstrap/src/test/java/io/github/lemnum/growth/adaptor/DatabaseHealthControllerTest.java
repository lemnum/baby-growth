package io.github.lemnum.growth.adaptor;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.lemnum.growth.adaptor.controller.DatabaseHealthController;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * 健康检查控制器：只验证「端口返回什么 → HTTP 响应什么」的翻译逻辑。
 * 端口实现（真的去查库）由 {@code FamilyMapperTest} 和 native 实跑覆盖。
 */
class DatabaseHealthControllerTest {

    @Test
    @DisplayName("数据库可用时返回 200 / UP")
    void upReturnsOk() {
        ResponseEntity<java.util.Map<String, Object>> response =
                new DatabaseHealthController(() -> true).database();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).containsEntry("database", "UP");
    }

    @Test
    @DisplayName("数据库不可用时返回 503 / DOWN，方便探针判定")
    void downReturnsServiceUnavailable() {
        ResponseEntity<java.util.Map<String, Object>> response =
                new DatabaseHealthController(() -> false).database();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).containsEntry("database", "DOWN");
    }
}
