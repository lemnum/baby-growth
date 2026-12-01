package com.babygrowth;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

    private static final Logger log = LoggerFactory.getLogger(BabyGrowthApplication.class);
    private static final String DEFAULT_DB_PATH = "./data/baby-growth.db";

    public static void main(String[] args) {
        ensureSqliteDirectory(args);
        SpringApplication.run(BabyGrowthApplication.class, args);
    }

    /**
     * SQLite 不会替你建目录：`./data/app.db` 而 `data/` 不存在时，报的是
     * {@code SQLITE_CANTOPEN (unable to open database file)}，看不出是缺目录。
     *
     * <p>这一步必须在 Spring 启动前做——Flyway 在容器初始化阶段就要连库，等到 Bean 里再建已经晚了。
     * 路径优先级：命令行 {@code --db.path=} > 环境变量 {@code DB_PATH} > 默认 {@code ./data/baby-growth.db}。
     */
    private static void ensureSqliteDirectory(String[] args) {
        String path = System.getenv().getOrDefault("DB_PATH", DEFAULT_DB_PATH);
        for (String arg : args) {
            if (arg.startsWith("--db.path=")) {
                path = arg.substring("--db.path=".length());
            }
        }
        if (path.startsWith("file:") || path.contains("mode=memory")) {
            return;
        }
        Path parent = Paths.get(path).toAbsolutePath().getParent();
        if (parent == null) {
            return;
        }
        try {
            Files.createDirectories(parent);
        } catch (Exception ex) {
            log.error("无法创建 SQLite 目录 {}", parent, ex);
        }
    }
}
