package com.babygrowth;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 宝宝成长日记后端启动类。
 *
 * <p>装配顺序：bootstrap 引入 adaptor / infrastructure / application，
 * 由 {@code com.babygrowth} 包扫描把三层 Bean 全部纳入容器。
 */
@SpringBootApplication
public class BabyGrowthApplication {

    public static void main(String[] args) {
        SpringApplication.run(BabyGrowthApplication.class, args);
    }
}
