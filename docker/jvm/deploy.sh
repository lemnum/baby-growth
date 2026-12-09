#!/usr/bin/env bash
# 部署 JVM 后端到线上：本地打 jar → 校验 md5 → 上传 → 服务器备份 + 换文件 + 重建容器
#
# 用法（在仓库根目录、Windows 的 Git Bash 里跑）：
#   bash docker/jvm/deploy.sh              # 只更新代码，1 分钟内上线
#   SKIP_BUILD=1 bash docker/jvm/deploy.sh # 已有产物，只传
#
# 环境变量（主机、域名、服务器目录都不入库，没有默认值）：
#   优先从本目录的 local.env 读（见 docker/local.env.example，已在 .gitignore），
#   也可用同名环境变量直接传入：
#   SSH_HOST         必填，user@host
#   PROD_DOMAIN      必填，对外域名，用于最后一步验证
#   COMPOSE_DIR      必填，服务器上 compose 项目目录
#   REMOTE_DIR       必填，服务器上 jar 所在目录
#   NGINX_CONTAINER  必填，nginx 容器名（主流程之外的探针借用它，自带 wget）
#   UPSTREAM_FILE    必填，nginx 上游文件路径
#
# 为什么用 up -d --force-recreate 而不是 docker compose restart：
#   restart 不会重新读 env_file，也不重算 compose 配置。改过 app.env 又只 restart 的话，
#   表现是"改了没生效"，极难查。重建容器 2 秒，没必要省。
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
JAR="${REPO_ROOT}/server/bootstrap/build/libs/bootstrap.jar"

LOCAL_ENV="${LOCAL_ENV:-$(dirname "$0")/local.env}"
if [ -f "$LOCAL_ENV" ]; then set -a; . "$LOCAL_ENV"; set +a; fi

: "${SSH_HOST:?未设置 SSH_HOST（user@host），写进 docker/jvm/local.env 或用环境变量传入}"
: "${PROD_DOMAIN:?未设置 PROD_DOMAIN，写进 docker/jvm/local.env 或用环境变量传入}"
: "${COMPOSE_DIR:?未设置 COMPOSE_DIR（服务器上 compose 项目目录）}"
: "${REMOTE_DIR:?未设置 REMOTE_DIR（服务器上 jar 所在目录）}"
: "${NGINX_CONTAINER:?未设置 NGINX_CONTAINER（nginx 容器名）}"
: "${UPSTREAM_FILE:?未设置 UPSTREAM_FILE（nginx 上游文件路径）}"
SERVICE=server-jvm

cd "$REPO_ROOT"

if [ "${SKIP_BUILD:-0}" != "1" ]; then
    echo "==> 1/5 打 jar（bootJar，约 40 秒；不跑 nativeCompile）"
    ./gradlew :server:bootstrap:bootJar --console=plain -q
fi

[ -f "$JAR" ] || { echo "!! 没有产物：$JAR" >&2; exit 1; }
LOCAL_MD5=$(md5sum "$JAR" | cut -d' ' -f1)
echo "==> 2/5 产物 ${LOCAL_MD5:0:12}…  $(du -h "$JAR" | cut -f1)"

echo "==> 3/5 上传"
scp -o ConnectTimeout=15 "$JAR" "${SSH_HOST}:${REMOTE_DIR}/app.jar.new"

echo "==> 4/5 服务器：校验 → 备份 → 换文件 → 重建"
ssh -o ConnectTimeout=15 "$SSH_HOST" "
    set -e
    cd ${REMOTE_DIR}
    REMOTE_MD5=\$(md5sum app.jar.new | cut -d' ' -f1)
    # 传输层/文件系统差异都可能悄悄改内容，不一致就停在这里，宁可不上线
    if [ \"\$REMOTE_MD5\" != \"${LOCAL_MD5}\" ]; then
        echo \"!! md5 不一致：本地 ${LOCAL_MD5} 远端 \$REMOTE_MD5（中止，app.jar 未动）\" >&2
        rm -f app.jar.new && exit 1
    fi
    cp -a app.jar app.jar.bak-\$(date +%Y%m%d-%H%M) 2>/dev/null || true
    mv app.jar.new app.jar
    # 只留最近 5 份备份，一份几十 MB，别把盘塞满
    ls -1t app.jar.bak-* 2>/dev/null | tail -n +6 | xargs -r rm -f
    cd ${COMPOSE_DIR}
    docker compose --profile jvm up -d --force-recreate ${SERVICE}
"

echo "==> 5/5 等健康"
for i in $(seq 1 60); do
    if ssh -o ConnectTimeout=8 "$SSH_HOST" "docker exec ${NGINX_CONTAINER} wget -q -O /dev/null -T 3 http://${SERVICE}:8080/api/health" 2>/dev/null; then
        echo "    通过（${i}s）"
        break
    fi
    sleep 1
    if [ "$i" = 60 ]; then
        echo "!! 60 秒内没起来，看日志：docker logs --tail 60 ${SERVICE}" >&2
        exit 1
    fi
done

echo -n "对外验证: "
curl -sS -m 8 "https://${PROD_DOMAIN}/api/health" || echo "（对外没通，先确认 nginx 入口指向 jvm：cat ${UPSTREAM_FILE}）"
echo
echo "完成。当前入口: $(ssh -o ConnectTimeout=8 "$SSH_HOST" "cat ${UPSTREAM_FILE}")"
