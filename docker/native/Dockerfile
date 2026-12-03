# GraalVM native 构建镜像
#
# 为什么要两个 JDK：
#   - Gradle 的 toolchain 在各模块里写死 Java 21，容器里只有 GraalVM 25 会直接报
#     "No matching toolchain"；
#   - native-image 必须是 25：21 的 native-image 不认 Spring Boot 4.2 AOT 生成的
#     reachability-metadata schema（见 server/bootstrap/build.gradle.kts 的注释）。
#
# 所以 JDK 21 从另一个镜像 COPY 进来，只用来跑 Gradle；编译镜像本身用 GraalVM 25。
# 在镜像层里 COPY 而不是挂宿主目录，是因为 Windows 宿主不保留符号链接，
# JDK 的 legal/ 目录会拷坏。
FROM eclipse-temurin:21-jdk AS jdk21

FROM ghcr.io/graalvm/native-image-community:25

COPY --from=jdk21 /opt/java/openjdk /opt/jdk21
ENV JDK21_HOME=/opt/jdk21

# 依赖缓存挂在 volume 上，第二次构建不用重新下载
ENV GRADLE_USER_HOME=/gradle-cache
