# 部署：单机 Docker + GraalVM native

> 本文只写**与具体机器无关的部署约定**：形态、约束、构建链、升级与回滚。
> 主机地址、机器规格、实测基准、服务器目录实况、巡检阈值属于内部运维信息，
> **不在本仓库**（本仓库会推送到远端）。需要那些实值的人去找运维口取。
>
> 表结构见 [`../db/schema.md`](../db/schema.md)；需求与决策的出处是 `ai_agents/docs/06-决策记录.md`（可选参考）；
> 上线前要改的开关见 `ai_agents/docs/09-上线清单.md` §B。

## 0. 三个变量

命令里不写死主机与域名，先在本机 shell 里设好（`SSH_HOST` 沿用 `docker/jvm/deploy.sh` 的变量名，脚本认它）：

```bash
export SSH_HOST=<user@host>          # SSH 目标
export APP_DIR=<应用目录>            # 数据与二进制所在目录，compose 里的挂载路径要与之对应
export PROD_DOMAIN=<对外域名>        # 如 baby.example.com
```

`app.env` 只在服务器上（`chmod 600`），不经 git、不进镜像，本文只给字段清单（§4）。

## 1. 形态与两套后端

单机 Docker：nginx 做入口、后端两套（JVM / native）同库并存、SQLite 单写者。
**同一时刻只跑一套**——Flyway 启动即迁移，SQLite 也只允许一个写者（Hikari 池按 1 配）。

| 服务 | profile | 定位 | 一次部署耗时 |
|---|---|---|---|
| `server-jvm` | `jvm` | **日常迭代（默认）** | 传 jar + 重建，秒级 |
| `server` | `native` | **长期稳定** | `nativeCompile` + 传二进制，十分钟级 |

结论先说：**日常迭代跑 JVM，native 作为长期稳定版本保留**。理由是改一次代码到线上生效的时间差一个数量级。native 的收益在**启动速度和常驻内存**（都小一个量级，适合内存紧张的机器），代价是构建链复杂（§5）与"编译能过、启动才炸"（§7）。具体基准数值属内部信息，不入本仓库。

## 2. 目录约定

compose 项目与数据分离：编排文件放在一个 compose 目录（下称 `$COMPOSE_DIR`），
**数据、二进制、备份留在 `$APP_DIR`**。compose 里所有挂载路径因此都写成指向
`$APP_DIR` 的**绝对路径**，不用相对的 `./`（有利有弊，好处是编排文件可整体搬走而不动数据）。

```
$APP_DIR/
├── backup.sh                   # 每日备份
├── app/
│   ├── app.env                 # 环境变量，chmod 600；compose 用绝对路径引用
│   ├── jvm/                    # ← JVM 版用这个（app.jar）
│   └── native/                 # ← native 版用这个
│       ├── baby-growth-server  # 可执行文件
│       └── lib*.so             # 8 个伴生库，必须在同目录
├── data/
│   ├── baby-growth.db          # SQLite（含 -wal / -shm）
│   └── files/                  # 图片，按年月分目录
└── backup/
```

**`lib*.so` 必须和二进制同目录**：它们是按 rpath `$ORIGIN` 找的，少一个就启动失败。

## 3. 容器编排

编排文件的**唯一事实源是 [`docker/docker-compose.yml`](../../docker/docker-compose.yml)**，
这里只记几条不写在文件里的约束：

- **两套都带 profile**，所以裸跑 `docker compose up -d` 不会启动任何东西（提示
  `no service selected`）。这是故意的：手滑把两套都拉起来，就是两个进程抢同一个
  SQLite WAL 库 + 两套启动期清理。
- `restart: unless-stopped` 而不是 `always`：`always` 在 docker daemon 重启时会把我们
  手动停掉的旧后端又拉起来。
- 两个容器都**不映射宿主端口**，nginx 经 `edge` 网络用容器名直连。
- jvm 镜像**不含代码**：jar 从 `$APP_DIR/app/jvm` 挂进来。打进镜像的话每改一行代码
  就要重建/推送/拉取一层几十 MB，公网往返几分钟，迭代就白快了。
- 两个 `mem_limit` 都留了 ffmpeg 子进程的余量：缩略图要 fork ffmpeg，子进程内存算在
  容器头上，一张 12MP 图峰值约 150m，压太低会在上传时被 OOM kill（表现是容器重启）。
  `JAVA_OPTS` 里堆与元空间都封顶、配 `ExitOnOutOfMemoryError`，让它在真撞上限时
  干脆退出由 restart 策略重来，而不是半死不活。

### 3.1 nginx 入口：一处可切换的上游

```nginx
# baby.conf.template（nginx 的 conf.d 目录）
include /etc/nginx/upstream/baby.conf;   # 内容只有一行 set $baby_upstream <容器名>:8080;

location /api/   { proxy_pass http://$baby_upstream; }
location /files/ { proxy_pass http://$baby_upstream; }
```

- **站点配置用 `*.template` + envsubst**：容器启动时渲染成 `conf.d/*.conf`。
  **改完模板必须 `docker compose restart nginx`**，reload 不会重新渲染。
- **不用 `upstream` 块**：upstream 里 server 的域名在*配置加载时*就要解析。被切走的那套
  停掉之后，nginx 下次重启（镜像更新、证书 reload 失败重来）会直接
  `host not found in upstream` 起不来。用变量 + `resolver 127.0.0.11` 时，解析不到只是
  那一路 502，nginx 本身照常启动。
- **`/api/` 与 `/files/` 必须指向同一个后端**：上传落到 A、读图去 B 的话，B 上还没有
  缩略图，全家人的照片会变成裂图或原图。
- `upstream/baby.conf` 是宿主目录挂载进容器（只读），**不是** envsubst 模板，所以换一行
  + `nginx -s reload` 就生效，不用重建容器；容器重建后也不会被重新渲染覆盖。
- 切换脚本先 `nginx -t` 再 `reload`：配置写错时 reload 会被拒，老 worker 继续跑，不会全站 502。

### 3.2 两个镜像

镜像定义在 `docker/jvm/Dockerfile` 与 `docker/native/Dockerfile.runtime`，只记为什么这么写：

- **不用 alpine**：native 产物动态链接 glibc，alpine 是 musl，直接跑不了。
- **JVM 镜像不用 eclipse-temurin**：基础镜像自带 `openjdk-21-jre-headless`，且 apt 源可换
  内网镜像，构建更快、不依赖 Docker Hub 的可用性。
- **`sh -c` + `exec`**：PID 1 是 java 本身，`docker stop` 的 SIGTERM 能直达 JVM 做优雅停机；
  否则要等 10 秒超时才 SIGKILL，正在写的 SQLite 事务会被打断。
- **必须装 ca-certificates**：调微信 `jscode2session` 是 HTTPS，缺 CA 会静默变成
  "微信登录失败，请重试"（`502/9002`），日志里只有一句 handshake_failure。
- **必须装 ffmpeg + libheif-examples**：缩略图/预览图由 ffmpeg 生成，HEIC（iPhone 直出）
  要先过 `heif-convert` 拼网格、转正方向。漏装不报错，只是所有图都回退成原图，
  日志里一句 `找不到可用的 ffmpeg`——线上表现为"相册很慢"，很难联想到镜像缺包。

## 4. 环境变量（`$APP_DIR/app/app.env`，chmod 600）

字段清单与取值约束（**值全是占位，真实值只在服务器上**）：

```ini
TZ=Asia/Shanghai
# native 的 System.getenv 按编译期 locale 解码中文，容器没 locale 时中文会变乱码。
# 设了也救不回已经固化的编解码，但能保证日志与子进程按 UTF-8 走（见下面的 *_B64）。
LANG=C.UTF-8
TOKEN_SECRET=<openssl rand -hex 32，服务器本地生成>

WECHAT_APPID=<小程序 appid>
WECHAT_SECRET=<小程序 AppSecret>
WECHAT_MOCK=false

DB_PATH=/data/baby-growth.db
FILE_ROOT=/data/files
# 缩略图/预览图的临时目录。必须落在可写挂载 /data 下：/app 是只读挂载，
# 用默认值 ./data/tmp 会解析成 /app/data/tmp，副本生成全部失败并回退原图（线上表现为图片加载很慢）
FILE_TMP=/data/tmp

SMS_PROVIDER=aliyun
ALIYUN_SMS_ACCESS_KEY_ID=<RAM 子用户 AK>
ALIYUN_SMS_ACCESS_KEY_SECRET=<RAM 子用户 SK>
# 签名名有中文时必须用 base64（UTF-8）：native 里 getenv 拿到的是乱码，
# 阿里云侧会报"签名不存在"。签名名本身不入库，现场 echo -n '<签名名>' | base64 取。
ALIYUN_SMS_SIGN_NAME_B64=<签名名的 base64>
ALIYUN_SMS_TEMPLATE_CODE=<模板 Code>

AUDIT_PROVIDER=tencent
AUDIT_SECRET_ID=<腾讯云子账号 SecretId>
AUDIT_SECRET_KEY=<腾讯云子账号 SecretKey>
AUDIT_BIZ_TYPE=babygrowth_text_mod
AUDIT_IMAGE_BIZ_TYPE=babygrowth_img_mod
AUDIT_REGION=<就近地域，如 ap-guangzhou>

LOGGING_LEVEL_IO_GITHUB_LEMNUM_GROWTH=INFO
```

`TZ` 在 native 下依然有效（GraalVM 读环境变量）；再挂 `/etc/localtime` 是双保险。

**这批变量在启动时一次性读取，改完必须重建容器**：

```bash
cd $COMPOSE_DIR && docker compose up -d --force-recreate server
```

`docker compose restart` 只是重启进程，**不会重新读 env_file**——改 env 后用它，
看到的现象是"配置没生效"，很容易误判成代码没读 env。

**管理员密码**：首次启动时随机生成、只在日志里出现一次。丢了就重置（PBKDF2 与代码同参）：

```bash
python3 - <<'PY'
import sqlite3, secrets, hashlib
pw = input('新密码: ')
salt = secrets.token_bytes(16)
dk = hashlib.pbkdf2_hmac('sha256', pw.encode(), salt, 210000, dklen=32)
cred = 'pbkdf2$210000$%s$%s' % (salt.hex(), dk.hex())
db = sqlite3.connect('<APP_DIR>/data/baby-growth.db', timeout=10)
db.execute('update sys_user_identity set credential=?, allow_login=1 '
           'where user_id=1 and provider="password"', (cred,))
db.commit()
PY
```

登录：`POST /api/auth/login/password`，body `{"username":"admin","password":"..."}`
（见 `docs/api/auth.md`）。

## 5. native 构建链（Windows 宿主上用 Docker 交叉编译）

产物必须是 Linux ELF，而 Windows 上的 native-image 只能出 .exe，所以在 Linux 容器里编。
脚本化版本是 `docker/native/build.sh`，下面是它展开后的动作。

```bash
# 1. 构建镜像：GraalVM 25 + 从 temurin 镜像 COPY 的 JDK 21
docker build -t baby-native-builder docker/native

# 2. 导出源码 —— 必须用 git archive，见下方三个致命细节
git archive --format=tar HEAD -o /tmp/bg-src.tar

# 3. 编译（十分钟级）
docker run -i --name bg-native-build --entrypoint sh \
  -v "$HOME/.gradle:/gradle-cache" \
  -v "docker/native/gradle-noproxy.properties:/gradle-cache/gradle.properties" \
  -e JAVA_HOME=/opt/jdk21 \
  -e GRAALVM_HOME=/usr/lib64/graalvm/graalvm-community-java25 \
  baby-native-builder \
  -c "mkdir -p /work && tar xf - -C /work && cd /work && \
      sh ./gradlew :server:bootstrap:nativeCompile --offline --no-daemon \
        -Porg.gradle.java.installations.paths=/opt/jdk21" \
  < /tmp/bg-src.tar

# 4. 取产物
docker cp bg-native-build:/work/server/bootstrap/build/native/nativeCompile out/native
```

**三个致命细节**

1. **必须 `git archive`，不能打包工作区**。开发机上可能有文件加密/过滤层：同一个
   `HealthController.java`，Java/PowerShell/git 读到明文，`tar` 读到密文。
   直接打包工作区，javac 报 **104 个 unmappable character**，且行号错位（换行解析已乱）。
   `git archive` 从对象库导出，不读工作区文件。

2. **Gradle 必须跑在 JDK 21 上，native-image 用 25**。Kotlin 编译器解析不了 GraalVM 25 的
   `java.version`（`25.0.2`），直接抛 `IllegalArgumentException: 25.0.2`；而 21 的
   native-image 不认 Boot 4.2 AOT 生成的 reachability-metadata schema。所以镜像里两个 JDK 各管一段。

3. **容器内的 Gradle 不能用宿主那份代理配置**。`~/.gradle/gradle.properties` 里常有
   `systemProp.http.proxyHost=127.0.0.1:7890`（宿主的本地代理），容器里 127.0.0.1 是容器自己，
   所有依赖解析都 `Connection refused`。用 `docker/native/gradle-noproxy.properties` 覆盖挂载。

## 6. 升级与回滚

默认路径是 **JVM**（日常迭代）。只有要发一个长期稳定版本时，才走 native。

### 6.1 日常升级（JVM，默认）

```bash
# 本地：只打 jar，不跑 nativeCompile
./gradlew :server:bootstrap:bootJar
md5sum server/bootstrap/build/libs/bootstrap.jar

scp server/bootstrap/build/libs/bootstrap.jar \
    $SSH_HOST:$APP_DIR/app/jvm/app.jar.tmp

# 服务器：校验 → 备份 → 换文件 → 重建容器
ssh $SSH_HOST 'cd '$APP_DIR'/app/jvm \
  && md5sum app.jar.tmp \
  && cp -a app.jar app.jar.bak-$(date +%Y%m%d-%H%M) \
  && mv app.jar.tmp app.jar \
  && cd '$COMPOSE_DIR' \
  && docker compose --profile jvm up -d --force-recreate server-jvm'
```

- 用 `up -d --force-recreate` 而不是 `docker compose restart`：**`restart` 不会重新读
  `env_file`**，改了 app.env 会以为生效了其实没有，这类问题排查起来极费时间。
- JVM 重启期间有短暂 502。要零空窗就先在另一个端口起、再切 nginx，本产品不值得这么复杂。
- 回滚：`app.jar.bak-*` 已经留了上一份，`mv` 回去再重建。
- 懒得敲就用 `docker/jvm/deploy.sh`：本地打 jar → 比对 md5 → 上传 → 服务器备份 + 换文件
  + 重建，一条命令。

### 6.2 发 native 版本（长期稳定）

```bash
bash docker/native/build.sh            # 本地交叉编译，十分钟级

cd out/native && tar czf /tmp/baby-native.tar.gz .
scp /tmp/baby-native.tar.gz $SSH_HOST:$APP_DIR/
ssh $SSH_HOST 'md5sum $APP_DIR/baby-native.tar.gz'

ssh $SSH_HOST 'cd '$APP_DIR'/app \
  && md5sum native/baby-growth-server \
  && mv native native.bak-$(date +%Y%m%d-%H%M) \
  && mkdir native && tar xzf '$APP_DIR'/baby-native.tar.gz -C native \
  && chmod +x native/baby-growth-server \
  && md5sum native/baby-growth-server \
  && cd '$COMPOSE_DIR' && docker compose --profile native up -d --force-recreate server'
```

**先备份再换**：`mv native native.bak-$(date +%Y%m%d-%H%M)` 再建目录解包，
不要 `rm -rf native` 之后再 mv——曾经有一次部署备份就是被自己删掉的，造成线上空窗。

**传完必须校验 md5**：本地与服务器两边 `md5sum` 一致才算传对，加密层/换行转换都可能悄悄改内容。

### 6.3 切换后端

```bash
cd $COMPOSE_DIR
./switch-backend.sh jvm        # 切到 JVM（日常）
./switch-backend.sh native     # 切到 native（长期稳定）
```

脚本做的事固定四步：**起目标 → 轮询 `/api/health`（最多 90 秒）→ 写 `upstream/baby.conf`
+ `nginx -t` + `reload` → 停旧的那套**。

顺序是硬约束：任何一步失败都在改 nginx 之前就退出，线上继续跑原来那套，不会空窗；
反过来（先停再起）既会有一段 502，新后端起不来时还会直接躺平。健康检查失败会直接退出并
打最近 40 行日志，**nginx 不动**。

## 7. native 化的三个坑（都是编译通过、启动才炸）

### 7.1 Mapper 的 JDK 代理没登记

```
MissingReflectionRegistrationUtils.reportProxyAccess
  RegistrationInviteMapper
```

`PersistenceRuntimeHints.MAPPERS` 漏了新增的 Mapper。JVM 模式下动态代理是运行期生成的，
**完全看不出问题**，只有 native 才暴露。

→ `PersistenceRuntimeHintsTest` 扫描 mapper 包下所有接口，逐个比对 `hints.proxies()`，
漏一个就失败。

### 7.2 Views 的 record 反射没登记

```
NoSuchMethodException: Views$PasswordCredential.<init>(long, String, boolean, String)
```

MyBatis 的 resultMap 用 constructor 映射，运行期要反射拿构造器。Views 里有 40 个 record，
手写必然漏（第一次就漏了 `PasswordCredential`，表现是登录 5000）。

→ 遍历 `Views.getDeclaredClasses()` 里的 record 统一登记，配测试断言每个都有 `TypeHint`。

### 7.3 java.desktop / AWT 被拖进镜像

```
NoClassDefFoundError: java/awt/GraphicsEnvironment
  at java.awt.Toolkit.loadLibraries
```

原来的 `JdkImageProbe` 用 `ImageIO` 读图片尺寸，把整套图形栈带了进来；GraalVM 对 AWT
只有部分支持，要跑得补一整套 metadata。

→ 换成 `HeaderImageProbe`，直接读文件头：PNG 读 IHDR 块固定偏移，JPEG 扫段找 SOF。
覆盖范围没变（原本也只有 PNG/JPEG），但不再解码整张图——10MB 的图读两个整数不该走解码器。

## 8. 验证

```bash
curl -sS https://$PROD_DOMAIN/api/health                       # {"status":"UP",...}
curl -o /dev/null -w '%{http_code}\n' https://$PROD_DOMAIN/api/me          # 401
curl -o /dev/null -w '%{http_code}\n' https://$PROD_DOMAIN/files/nope.jpg  # 404
curl -sS -X POST https://$PROD_DOMAIN/api/auth/login/password \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"<首次启动日志里的随机密码>"}'
```

图片链路另外验一次（上传后看返回的 width/height 与真实尺寸是否一致）。

## 9. 备份

`$APP_DIR/backup.sh` 由 crontab 每天跑一次，**时间要避开**应用自身的回收站清理任务与
镜像自动更新窗口（两者都在凌晨，具体时刻见内部运维文档）。

服务器不一定有 `sqlite3` CLI，用 python3 的 `Connection.backup()`（等价 `.backup`，能正确
合并 WAL；直接 `cp` .db 会漏掉未 checkpoint 的事务，恢复出来"少最后几条"且静默）。

库与图片各保留若干天（具体天数按磁盘水位定，见内部运维文档）。

**备份仍在同一块盘，等于没有异地副本**——这是已知缺口，异地备份见
`ai_agents/docs/09-上线清单.md` §D。

## 10. 切回 / 出问题时

两套随时可以互换，数据目录不变（SQLite 与 Flyway 版本两边一致，切换时日志里是
`Schema "main" is up to date`）：

```bash
cd $COMPOSE_DIR
./switch-backend.sh native     # 切到 native：启动几乎瞬时，回滚感觉不到
./switch-backend.sh jvm        # 切回来
```

**JVM 起不来**：脚本在健康检查阶段就中止，nginx 仍指向 native，可以慢慢看
`docker logs baby-server-jvm`。常见原因是 jar 没挂上（`unable to access jarfile`）或
`JAVA_OPTS` 里堆太小（`OutOfMemoryError`，容器退出）。

**两套都起不来**：先 `docker ps -a` 看容器状态，再
`docker compose --profile jvm up -d --force-recreate server-jvm`。数据目录只读挂载也没关系，
Flyway 会跳过迁移。

**回滚代码**：`app/jvm/app.jar.bak-*`、`app/native.bak-*` 都留了上一份，换回去 + 重建容器即可。

**别手工 `docker start` 两个容器**：那就是两个进程抢同一个 SQLite WAL 库。切换只走脚本。
