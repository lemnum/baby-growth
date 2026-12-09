#!/usr/bin/env bash
# 切换线上后端：jvm（日常迭代） <-> native（长期稳定）
#
# 顺序固定：起新的 → 等健康 → 改 nginx 上游 → reload → 停旧的。
# 前三步里任何一步失败都在"改 nginx"之前退出，线上继续跑原来那套，不会空窗。
# 反过来（先停旧的再起新的）会有一段 502，而且新后端起不来时就直接躺平了。
#
# 用法：
#   ./switch-backend.sh jvm        # 切到 JVM（日常迭代）
#   ./switch-backend.sh native     # 切到 native（长期稳定）
#
# 前置：
#   - 本脚本与 docker-compose.yml 同级，在 compose 项目目录下运行
#   - nginx 上游文件由 UPSTREAM_FILE 指定，被 nginx 容器以 :ro 挂到 /etc/nginx/upstream
#   - nginx 的站点配置里 include 了它，并用变量形式 proxy_pass（见 docs/dev/deploy.md §3.1）
#   - 主机无关的路径与容器名从同目录的 local.env 读（见 docker/local.env.example），
#     或直接用同名环境变量传入
set -euo pipefail
cd "$(dirname "$0")"

LOCAL_ENV="${LOCAL_ENV:-$(dirname "$0")/local.env}"
if [ -f "$LOCAL_ENV" ]; then set -a; . "$LOCAL_ENV"; set +a; fi

: "${UPSTREAM_FILE:?未设置 UPSTREAM_FILE（nginx 上游文件路径），写进同目录 local.env}"
: "${NGINX_CONTAINER:?未设置 NGINX_CONTAINER（nginx 容器名），写进同目录 local.env}"
: "${PROD_DOMAIN:?未设置 PROD_DOMAIN（对外域名），写进同目录 local.env}"

BACKEND="${1:-}"
case "$BACKEND" in
  jvm)
    SVC=server-jvm;  CNAME=baby-server-jvm;  DNS=baby-server-jvm:8080
    OLD_SVC=server;  OLD_PROFILE=native;     OLD_CNAME=baby-server
    ;;
  native)
    SVC=server;      CNAME=baby-server;      DNS=baby-server:8080
    OLD_SVC=server-jvm; OLD_PROFILE=jvm;     OLD_CNAME=baby-server-jvm
    ;;
  *)
    echo "用法: $(basename "$0") jvm|native" >&2
    exit 2
    ;;
esac

# UPSTREAM_FILE / NGINX_CONTAINER / PROD_DOMAIN 已在上方校验，这里直接用

# 探针借用 nginx 容器：它是 alpine，自带 busybox wget；两个业务镜像里都没有 curl。
# 直接探容器名解析不到就是失败——正好也验证了 edge 网络的 DNS 正常。
probe() {
    docker exec "$NGINX_CONTAINER" wget -q -O /dev/null -T 3 "http://${DNS}/api/health"
}

echo "==> 1/4 启动 ${SVC}（profile: ${BACKEND}）"
docker compose --profile "$BACKEND" up -d "$SVC"

echo -n "==> 2/4 等 ${DNS} 的 /api/health"
ok=""
for i in $(seq 1 90); do
    if probe >/dev/null 2>&1; then
        ok=1
        echo " 通过（${i}s）"
        break
    fi
    sleep 1
    echo -n "."
done

if [ -z "$ok" ]; then
    echo
    echo "!! ${CNAME} 90 秒内没有通过健康检查，切换中止；nginx 仍指向原来的后端" >&2
    echo "!! 最近日志：" >&2
    docker logs --tail 40 "$CNAME" >&2 || true
    exit 1
fi

echo "==> 3/4 nginx 入口指向 ${DNS}"
printf 'set $baby_upstream %s;\n' "$DNS" > "$UPSTREAM_FILE"
# 先 nginx -t 再 reload：配置错时 reload 会被拒，老 worker 继续跑，不会全站 502
docker exec "$NGINX_CONTAINER" nginx -t
docker exec "$NGINX_CONTAINER" nginx -s reload

echo "==> 4/4 停掉旧的 ${OLD_SVC}（禁止两套同时写同一个 SQLite）"
if [ "$(docker inspect -f '{{.State.Running}}' "$OLD_CNAME" 2>/dev/null || echo false)" = "true" ]; then
    docker compose --profile "$OLD_PROFILE" stop "$OLD_SVC"
else
    echo "    ${OLD_CNAME} 本来就没在跑"
fi

echo
echo -n "对外验证: "
curl -sS -m 8 "https://${PROD_DOMAIN:?切换后要对外验证，请先设置 PROD_DOMAIN}/api/health" \
  || echo "（健康接口没通，先看 docker logs ${CNAME}）"
echo
echo "当前后端: ${BACKEND} → ${DNS}"
