#!/bin/bash
# 编 Linux native 二进制（在 Windows 宿主上用 Docker 交叉编译）
#
# 为什么不在宿主直接 nativeCompile：
#   Windows 上的 native-image 只能产出 .exe，服务器要的是 Linux ELF。
#
# 为什么源码必须走 git archive：
#   这台机器上有文件加密/过滤层——同一个 HealthController.java，
#   Java/PowerShell/git 读到 678 字节明文，tar 读到 1702 字节密文。
#   直接打包工作区，javac 会报 104 个 unmappable character。
#   git archive 从对象库导出，不读工作区文件，绕开了这一层。
#
# 为什么 Gradle 跑在 JDK 21 上、native-image 用 25：
#   Kotlin 编译器解析不了 GraalVM 25 的 java.version（25.0.2）会直接抛
#   IllegalArgumentException；而 21 的 native-image 不认 Boot 4.2 的
#   reachability-metadata schema。所以两个 JDK 各管一段。
#
# 用法：bash docker/native/build.sh
set -euo pipefail

# 先取绝对路径再 cd：用 bash docker/native/build.sh 调用时 $0 是相对路径，
# docker 的 -v / 只接受绝对路径，否则报 "includes invalid characters for a local volume name"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
cd "$REPO_ROOT"

echo "==> 1/4 构建编译镜像"
docker build -t baby-native-builder docker/native

echo "==> 2/4 导出源码（git archive，避开文件加密层）"
git archive --format=tar HEAD -o /tmp/bg-src.tar

echo "==> 3/4 编译（约 10 分钟）"
docker rm -f bg-native-build >/dev/null 2>&1 || true
MSYS_NO_PATHCONV=1 docker run -i --name bg-native-build --entrypoint sh \
  -v "$HOME/.gradle:/gradle-cache" \
  -v "$SCRIPT_DIR/gradle-noproxy.properties:/gradle-cache/gradle.properties" \
  -e JAVA_HOME=/opt/jdk21 \
  -e GRAALVM_HOME=/usr/lib64/graalvm/graalvm-community-java25 \
  baby-native-builder \
  -c "mkdir -p /work && tar xf - -C /work && cd /work && \
      sh ./gradlew :server:bootstrap:nativeCompile --no-daemon \
        -Porg.gradle.java.installations.paths=/opt/jdk21 --console=plain \
        --offline" \
  < /tmp/bg-src.tar

echo "==> 4/4 取产物"
rm -rf out/native
docker cp bg-native-build:/work/server/bootstrap/build/native/nativeCompile out/native
docker rm -f bg-native-build >/dev/null
ls -lh out/native/
