# ffmpeg：位置、版本、HEIC

展示副本（缩略 400 / 预览 1280）由服务端 ffmpeg 生成，设计见
`ai_agents/docs/08-数据库表设计.md` §8.9，读侧回退链见 `docs/api/file.md` §5.1。
这份文档只记"ffmpeg 在哪儿、什么版本、能吃什么格式"——换机器要改这里。

## 两台机器

| 环境 | 路径 | 版本 |
|---|---|---|
| 开发机（Windows，`D:\project\daily`） | `D:\Program Files\ffmpeg\bin\ffmpeg.exe` | `n9.1-10-g918444b930-20261204`（BtbN GPL 静态构建） |
| 运行镜像（Linux） | `/usr/bin/ffmpeg` | Debian trixie 仓库版，**7.1，读不了 HEIC**，见下 |

开发机原来是 gyan.dev 的 `2023-11-02 ... full_build`，2026-12 换成了 BtbN 的 9.1：
**HEIC 支持是 8.1 才进主干的**（changelog：`ffmpeg CLI tiled HEIF support`），2023 年的构建
打开 HEIC 会直接报 `moov atom not found`。

替换方式：把新包 `bin/` 下的 `ffmpeg.exe` / `ffprobe.exe` / `ffplay.exe` 覆盖进
`D:\Program Files\ffmpeg\bin\`，PATH 不用动。要回滚就去 gyan.dev 的 builds 归档页拿
`ffmpeg-2023-11-02-...-full_build` 再覆盖回去。

## 为什么不能只写 `ffmpeg`

`application.yml` 的默认值是裸名 `ffmpeg`（`app.image.ffmpeg`，环境变量 `IMAGE_FFMPEG`），
靠 PATH 解析。这在服务器上没问题，在本机有两个坑：

1. **进程不一定继承到完整 PATH**。IDE、后台任务、受限沙盒里起的 JVM，PATH 常常是残缺的，
   `where ffmpeg` 在终端能查到、在进程里却 `IOException`。表现是启动日志出现
   `找不到可用的 ffmpeg ... 展示副本将不会生成`，然后列表一直是原图。
2. **PATH 里不止一个 ffmpeg**。这台机器上还有一个 octave 自带的
   `C:\Users\fcp2k\AppData\Local\octave-11.3.0-w64-64\mingw64\bin\ffmpeg.exe`（旧版，
   读不了 HEIC），谁先命中取决于 PATH 顺序，测试结果会跟着装过的软件飘。

所以本机的正确姿势是**给绝对路径**，别指望解析：

```bash
# 临时跑一次（IDEA 里填到 Run Configuration 的 VM options 也行）
IMAGE_FFMPEG="D:\Program Files\ffmpeg\bin\ffmpeg.exe" ./gradlew :server:bootstrap:bootRun

# 或者直接给 Spring 传属性，优先级更高
-Dapp.image.ffmpeg="D:\Program Files\ffmpeg\bin\ffmpeg.exe"
```

运行镜像里保持裸名 `ffmpeg` 就行，`apt-get install ffmpeg` 已经把 `/usr/bin/ffmpeg` 放上 PATH。

## HEIC（这块是坑，写细一点）

iPhone 相册直出是 HEIC。它和 JPG 的区别不只是编码，**结构上就不是一张图**：一个文件里有
主图、内嵌缩略图、alpha 通道，各占一条视频流。ffmpeg 用 mov 解复用器把它当"多轨容器"打开：

```
$ ffmpeg -i example.heic
Stream #0:0  hevc  (Main)  1280x854   ← 主图
Stream #0:1  hevc  (Main)   320x212   ← 内嵌缩略图
Stream #0:2  hevc  (Main)  1280x854   ← 第二张图 / alpha
Stream #0:3  hevc  (Main)   320x212
```

两个直接后果：

- **必须 `-map 0:v:0`，不能 `-map 0:v`。** 后者的意思是"所有视频流都映进这个输出"，
  jpg 只能装一条流，image2 复用器于是报
  `Cannot write more than one file with the same name` 并以非 0 退出——一张 iPhone 原图
  就这样被记成"生成失败"，三次之后彻底放弃。`FfmpegVariantDeriver` 里固定用 `0:v:0`，
  `FfmpegVariantDeriverTest#multiStreamInputTakesPrimaryStreamOnly` 守着这条。
- **alpha 会丢。** 只取第一条流 = 只要颜色，透明区域被拍平。目标格式是 jpg，本来也没有
  透明通道；照片类内容不受影响。

实测（本机 9.1，`libheif` 的 `examples/example.heic` 702KB）：
`1280x854 → preview 1280x854 / thumb 400x266`，退出码 0。

**没验证的**：`irot`/`imir`（HEIC 用容器里的旋转属性而不是 EXIF 表达方向）。ffmpeg 理论上会
按显示矩阵转，但手上没有带旋转的真实样张，**竖拍 iPhone 照片会不会躺倒要拿真机原图确认一次**。

## 服务端还差一截

`debian:trixie-slim` 的 ffmpeg 是 7.1，在 8.1 之前，**读不了 HEIC**（连容器都打不开）。
也就是说：本地能转 HEIC 了，线上还不行，上传 HEIC 会走"失败三次 → 回退原图"的老路。

两条路，等真机样张证明"HEIC 真会到达服务端"再选：

| 方案 | 代价 | 说明 |
|---|---|---|
| 镜像里换 BtbN 的 linux64 静态包（8.1+） | 约 +130MB，且版本要自己钉住 | 代码只认一个工具，`Dockerfile.runtime` 加一步下载+解压即可 |
| `apt install libheif-examples` 用 `heif-convert` 先转 JPG | 约 +2MB | libheif 是参考实现，网格/旋转/alpha 都正确，但要多一条代码分支和一个可执行文件 |

前者的隐患是 ffmpeg 对 HEIC 的支持走 mov 解复用，网格分块（iPhone 的 HEIC 通常是 8×6 张
小图拼的）是否都还原得对，得用真机样张验；后者的隐患是多一个工具。

## 怎么确认它真的能转

自动化：`FfmpegVariantDeriverTest`（`server/infrastructure/src/test`）。它按
`-Dapp.image.ffmpeg` → `IMAGE_FFMPEG` → 本机绝对路径 → PATH 的顺序找可执行文件，
一个都找不到就整类跳过（`assumeTrue`），所以在没装 ffmpeg 的机器上不会红。

```bash
./gradlew :server:infrastructure:test --tests "*FfmpegVariantDeriverTest*"
```

7 条，验的是像素和磁盘（顺序由 `ImageVariantE2ETest` 的假实现验）：横图/竖图缩放、
小图不放大、多流输入只取第一流、adopt 后临时区为空、坏图不留半成品、
`cleanTemp` 只删过期的、ffmpeg 不在时立刻抛。

手工复现一条命令（就是后端拼的那串，`\,` 是 ffmpeg 滤镜图自己的逗号转义）：

```bash
"D:\Program Files\ffmpeg\bin\ffmpeg.exe" -hide_banner -nostdin -loglevel error -y \
  -threads 1 -i src.heic \
  -map 0:v:0 -vf "scale=min(1280\,iw):-2" -q:v 4 preview.jpg \
  -map 0:v:0 -vf "scale=min(400\,iw):-2"  -q:v 5 thumb.jpg
```

## 已知取舍

- **两档是两次解码**（各自独立 filter graph），不是 `filter_complex split`。
  9 张图多解一次 2000px 的图几十毫秒，换命令里没有第二层转义——出错时报的是
  能看懂的那句，而不是 `Invalid argument`。
- **`-threads 1`**：ffmpeg 默认会按核数开线程，服务器只有 1.9G 内存，一张 4000px 的图
  能把内存吃到换页。串行也符合"异步补生成"的定位。
