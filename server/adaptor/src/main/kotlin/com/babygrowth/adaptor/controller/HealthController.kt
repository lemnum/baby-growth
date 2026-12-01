package com.babygrowth.adaptor.controller

import java.time.Instant
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * 健康检查接口，供小程序 / Kuikly 联调时确认后端可达。
 */
@RestController
@RequestMapping("/api/health")
class HealthController {

    @GetMapping
    fun health(): Map<String, Any> = mapOf(
        "status" to "UP",
        "service" to "baby-growth-server",
        "timestamp" to Instant.now().toString(),
    )
}
