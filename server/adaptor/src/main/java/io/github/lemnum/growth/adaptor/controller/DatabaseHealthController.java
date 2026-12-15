package io.github.lemnum.growth.adaptor.controller;

import io.github.lemnum.growth.application.port.DatabaseHealthPort;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 数据库健康检查：给容器探针 / 本地排障用。
 *
 * <p>{@code GET /api/health} 只说明进程活着（不碰数据库）；这个接口会真去库里跑一次查询，
 * 数据库挂了返回 503，方便 kubernetes / compose 的 readinessProbe 直接判。
 */
@RestController
@RequestMapping("/api/health")
public class DatabaseHealthController {

    private final DatabaseHealthPort databaseHealthPort;

    public DatabaseHealthController(DatabaseHealthPort databaseHealthPort) {
        this.databaseHealthPort = databaseHealthPort;
    }

    @GetMapping("/db")
    public ResponseEntity<Map<String, Object>> database() {
        boolean up = databaseHealthPort.databaseReachable();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("database", up ? "UP" : "DOWN");
        body.put("timestamp", Instant.now().toString());

        return ResponseEntity.status(up ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE).body(body);
    }
}
