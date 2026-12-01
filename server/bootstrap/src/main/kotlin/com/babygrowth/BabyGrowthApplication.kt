package com.babygrowth

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

/**
 * 宝宝成长日记后端启动类。
 *
 * 装配顺序：bootstrap 引入 adaptor / infrastructure / application，
 * 由 `com.babygrowth` 包扫描把三层 Bean 全部纳入容器。
 */
@SpringBootApplication
class BabyGrowthApplication

fun main(args: Array<String>) {
    runApplication<BabyGrowthApplication>(*args)
}
