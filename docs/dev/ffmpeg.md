# ffmpeg：位置、版本、怎么验

展示副本（缩略 400 / 预览 1280）由服务端 ffmpeg 生成，设计见
`ai_agents/docs/08-数据库表设计.md` §8.9，读侧回退链见 `docs/api/file.md` §5.1。
这份文档只记"ffmpeg 在哪儿、什么版本、怎么确认它真能转"——换机器、换机器人都要改这里。

## 两台机器

| 环境 | 路径 | 版本 |
|---|---|---|
| 开发机（Windows，`D:\project\daily`） | `D:\Program Files\ffmpeg\bin\ffmpeg.exe` | `2023-11-02-git-4dbfb52230-full_build-www.gyan.dev` |
| 运行镜像（Linux） | `/usr/bin/ffmpeg` | Debian 仓库版，装法见 `docker/native/Dockerfile.runtime` |

## 为什么不能只写 `ffmpeg`

`application.yml` 的默认值是裸名 `ffmpeg`（`app.image.ffmpeg`，环境变量 `IMAGE_FFMPEG`），
靠 PATH 解析。这在服务器上没问题，在本机有两个坑：

1. **进程不一定继承到完整 PATH**。IDE、后台任务、受限沙盒里起的 JVM，PATH 常常是残缺的，
   `where ffmpeg` 在终端能查到、在进程里却 `IOException`。表现是启动日志出现
   `找不到可用的 ffmpeg ... 展示副本将不会生成`，然后列表一直是原图。
2. **PATH 里不止一个 ffmpeg**。这台机器上还有一个 octave 自带的
   `C:\Users\fcp2k\AppData\Local\octave-11.3.0-w64-64\mingw64\bin\ffmpeg.exe`，
   谁先命中取决于 PATH 顺序，测试结果会跟着装过的软件飘。

所以本机的正确姿势是**给绝对路径**，别指望解析：

```bash
# 临时跑一次（IDEA 里填到 Run Configuration 的 VM options 也行）
IMAGE_FFMPEG="D:\Program Files\ffmpeg\bin\ffmpeg.exe" ./gradlew :server:bootstrap:bootRun

# 或者直接给 Spring 传属性，优先级更高
-Dapp.image.ffmpeg="D:\Program Files\ffmpeg\bin\ffmpeg.exe"
```

运行镜像里保持裸名 `ffmpeg` 就行，`apt-get install ffmpeg` 已经把 `/usr/bin/ffmpeg` 放上 PATH。

## 怎么确认它真的能转

自动化：`FfmpegVariantDeriverTest`（`server/infrastructure/src/test`）。它按
`-Dapp.image.ffmpeg` → `IMAGE_FFMPEG` → 本机绝对路径 → PATH 的顺序找可执行文件，
一个都找不到就整类跳过（`assumeTrue`），所以在没装 ffmpeg 的机器上不会红。

```bash
./gradlew :server:infrastructure:test --tests "*FfmpegVariantDeriverTest*"
```

它验的是像素和磁盘，不是调用顺序（顺序由 `ImageVariantE2ETest` 的假实现验）：
2400×1800 → 1280×960 / 400×300、小图不放大、adopt 后临时区为空、坏图不留半成品、
`cleanTemp` 只删过期的。

手工复现一条命令（就是后端拼的那串，`\,` 是 ffmpeg 滤镜图自己的逗号转义）：

```bash
"D:\Program Files\ffmpeg\bin\ffmpeg.exe" -hide_banner -nostdin -loglevel error -y \
  -threads 1 -i src.jpg \
  -map 0:v -vf "scale=min(1280\,iw):-2" -q:v 4 preview.jpg \
  -map 0:v -vf "scale=min(400\,iw):-2"  -q:v 5 thumb.jpg
```

## 已知限制

- **HEIC 转不了**。本机这版 `ffmpeg -formats | grep -i heic` 是空的，只有 `avif`；
  `-decoders` 里有 `hevc` 但没有 HEIC 封装。iPhone 直传 `.heic` 会 exit≠0，
  落到 `variant_attempts`，到 3 次后不再重试，读侧回退原图。
  实际影响大概率为零：`wx.chooseMedia` 在 iOS 上给的临时文件已经是 JPG。
  真出问题时按"上传时就转码"补，不要在生成侧做特判。
- **两档是两次解码**（各自独立 filter graph），不是 `filter_complex split`。
  9 张图多解一次 2000px 的图几十毫秒，换命令里没有第二层转义——出错时报的是
  能看懂的那句，而不是 `Invalid argument`。
- **`-threads 1`**：ffmpeg 默认会按核数开线程，服务器只有 1.9G 内存，一张 4000px 的图
  能把内存吃到换页。串行也符合"异步补生成"的定位。
