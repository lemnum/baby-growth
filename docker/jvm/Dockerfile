# JVM 运行镜像：日常快速迭代用
#
# 与 native 只差启动方式和部署节奏：
#   jvm    jar + JRE，启动 8~15s，常驻 300~400MB；改完代码传个 jar + restart 就生效
#   native 预编译二进制，启动 0.13s，常驻约 90MB；要 nativeCompile 几分钟
# 所以平时都跑这套，native 留着做长期稳定版本（docs/10-部署方案.md §3）。
#
# 两个关键决定：
#
# 1) **不把 jar 打进镜像**。jar 通过 /opt/baby-growth/app/jvm:/app 挂进来，
#    升级只传 40MB 文件 + restart。打进镜像的话每改一行代码就要重建/推送/拉取
#    一层 40MB，而本地机器到这台服务器是公网，一次要几分钟——迭代就白快了。
#    代价是镜像本身不含代码，必须挂载才能启动（漏挂会报 unable to access jarfile）。
#    部署走 docker/jvm/deploy.sh（打 jar → 校验 md5 → 上传 → 备份 → 重建）。
#
# 2) 基础镜像与 native 运行镜像同为 debian:trixie-slim。不用 eclipse-temurin：
#    那要从 Docker Hub 拉，这台机器对 index.docker.io 是走镜像源、体验很差；
#    trixie 自带 openjdk-21-jre-headless（21.0.13），apt 源还能换成腾讯云内网，
#    构建 10 秒级完成。
FROM debian:trixie-slim

# 腾讯云机器上换成内网源：公网 deb.debian.org 实测要 8 分钟以上。
# 不在腾讯云的机器去掉这行 sed 即可。
RUN sed -i 's|deb.debian.org|mirrors.tencentyun.com|g' /etc/apt/sources.list.d/debian.sources \
    && apt-get update \
    && apt-get install -y --no-install-recommends \
         openjdk-21-jre-headless \
         ca-certificates \
         tzdata \
         ffmpeg \
         libheif-examples \
    && rm -rf /var/lib/apt/lists/*

# 装的东西和 native 运行镜像完全一致，原因也一样：
#   ca-certificates  调微信 jscode2session 是 HTTPS，缺 CA 会静默变成"登录失败"
#   ffmpeg          缩略图/预览图生成器（docs/api/file.md §5.1），漏装只是全退回原图
#   libheif-examples 提供 heif-convert，iPhone 直出的 HEIC 要先拼网格、转正方向

WORKDIR /app

# sh -c + exec：PID 1 是 java 本身，docker stop 的 SIGTERM 能直达 JVM 做优雅停机
# （直接 exec java 的话 docker stop 要等 10s 超时才 SIGKILL，正在写的 SQLite 事务会被打断）
# JAVA_OPTS 由 compose 注入：堆/元空间必须封顶，这台机器只有 2G
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
