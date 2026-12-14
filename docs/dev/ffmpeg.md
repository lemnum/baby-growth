# ffmpeg：位置、版本、HEIC

展示副本（缩略 400 / 预览 1280）由服务端的两个外部工具生成：`ffmpeg` 缩图、`heif-convert`
（libheif）把 HEIC 解成普通 JPEG。图片展示副本的字段见 [`../db/schema.md`](../db/schema.md) 的 `diary_image`，
读侧回退链见 `docs/api/file.md` §5.1。这份文档只记"工具在哪儿、什么版本、为什么需要两个"。

## 两台机器

| 环境 | 工具 | 路径 | 版本 |
|---|---|---|---|
| 开发机（Windows，`D:\project\daily`） | ffmpeg | `D:\Program Files\ffmpeg\bin\ffmpeg.exe` | `n9.1-10-g918444b930-20261204`（BtbN GPL 静态构建） |
| | heif-convert | `D:\Program Files\libheif\mingw64\bin\heif-convert.exe` | libheif `1.23.7`（MSYS2 包解出来的，见下节） |
| 运行镜像（Linux） | ffmpeg | `/usr/bin/ffmpeg` | Debian trixie `7.1.5` |
| | heif-convert | `/usr/bin/heif-convert` | libheif `1.23`（`libheif-examples`） |

开发机原来是 gyan.dev 的 `2023-11-02 ... full_build`，2026-12 换成了 BtbN 的 9.1：
**8.1 起 ffmpeg CLI 才有 tiled HEIF 支持**，2023 年的构建连 HEIC 都打不开
（`moov atom not found`）。替换方式是把新包 `bin/` 下三个 exe 覆盖进
`D:\Program Files\ffmpeg\bin\`，PATH 不用动；回滚去 gyan.dev 的 builds 归档页拿旧包。

## 为什么不能只写 `ffmpeg`

`application.yml` 的默认值是裸名（`app.image.ffmpeg` / `app.image.heif`，环境变量
`IMAGE_FFMPEG` / `IMAGE_HEIF`），靠 PATH 解析。服务器上没问题，本机有两个坑：

1. **进程不一定继承到完整 PATH**。IDE、后台任务、受限沙盒里起的 JVM，PATH 常常是残缺的，
   `where ffmpeg` 在终端能查到、在进程里却 `IOException`。表现是启动日志出现
   `找不到可用的 ffmpeg ... 展示副本将不会生成`，然后列表一直是原图。
2. **PATH 里不止一个 ffmpeg**。这台机器上还有 octave 自带的
   `C:\Users\fcp2k\AppData\Local\octave-11.3.0-w64-64\mingw64\bin\ffmpeg.exe`（2023 年的旧版），
   谁先命中取决于 PATH 顺序，测试结果会跟着装过的软件飘。

所以本机给绝对路径：

```bash
IMAGE_FFMPEG="D:\Program Files\ffmpeg\bin\ffmpeg.exe" ./gradlew :server:bootstrap:bootRun
# 或给 Spring 传属性，优先级更高
-Dapp.image.ffmpeg="D:\Program Files\ffmpeg\bin\ffmpeg.exe"
```

## Windows 上装 libheif（`heif-convert`）

`winget` / `choco` / `scoop` 都没有这个命令行工具（只有 GUI 转换器和 WIC 解码扩展），
WSL 在这台机器的沙盒里被黑名单挡着，所以用 MSYS2 的预编译包：**解到同一个目录就行，
不装包管理器、不改系统 PATH**。装完在 `D:\Program Files\libheif\mingw64\bin`，
exe 与 DLL 同目录——Windows 加载器先看 exe 所在目录，不看 PATH 也能跑。

包按依赖闭包拿全，一次解到同一目录（包内结构是 `mingw64/bin`、`mingw64/lib`）：

```bash
for p in *.pkg.tar.zst; do
  "/c/Program Files/7-Zip/7z" x -so "$p" | tar -xf - -C "/d/Program Files/libheif"
done
```

三个坑，都踩过：

1. **`cc-libs` / `gcc-libs` 只有 2KB**，是元包。真正的 `libgcc_s_seh-1.dll`、
   `libstdc++-6.dll` 在 `mingw-w64-x86_64-libgcc` 和 `...-libstdc++` 里（GCC 16 把它俩拆出来了）。
2. `libtiff-6.dll` 还要 `libLerc` / `libdeflate` / `libjbig-0` / `liblzma-5` / `libzstd`。
3. `libkvazaar-7.dll`（libheif 静态链上的 HEVC 编码器）要 `libcryptopp.dll`，
   MSYS2 的包名是 `mingw-w64-x86_64-crypto%2B%2B`（URL 里 `+` 要编码成 `%2B`）。

**没有 `heif-convert` 的独立包**：MSYS2 只给 `heif-dec.exe`。上游早就把它改名成
`heif-dec` 了，Debian 上 `/usr/bin/heif-convert` 就是指向它的软链（md5 一致），
所以 `cp heif-dec.exe heif-convert.exe` 即可，配置里的默认值不用动。

漏 DLL 的表现很坏：**什么都不打印**。Git Bash 里只有 `exit=127`，
PowerShell 里才拿到真实错误码 `-1073741515`（`0xC0000135`，STATUS_DLL_NOT_FOUND）。
装完先跑一次 `heif-convert --version`，出 `1.23.7` 才算成。

**这台开发机的 `bin` 已加进用户 PATH**（改的是 `HKCU\Environment`，没动系统 PATH，
目录里也只剩 `heif-*` 六个 exe，不会和 `xz`/`zstd`/`tiff*` 撞名）。新开的终端和 IDE
直接能命中裸名，`application.yml` 的默认值就够用；已经开着的进程不会自动刷新环境，
重启一次即可。不想重启就显式传路径（ffmpeg 仍然建议这么干，理由见上一节）：

```bash
IMAGE_HEIF="D:\Program Files\libheif\mingw64\bin\heif-convert.exe" \
IMAGE_FFMPEG="D:\Program Files\ffmpeg\bin\ffmpeg.exe" \
./gradlew :server:bootstrap:bootRun
```

## HEIC：ffmpeg 能读，但读得不对

iPhone 相册直出是 HEIC。它**结构上不是一张图**：主图往往是一个不含像素的 `grid` 项，
底下是几十个 512×512 的独立 tile；方向不在像素里，挂在 `irot` 属性上。ffmpeg 把 HEIF
当 mov 容器读、只认"流"，于是有三类问题，都实测过：

| 坑 | 表现 | 谁中招 |
|---|---|---|
| 打不开 | `moov atom not found` / `error reading header` | 2023 构建全中；trixie 7.1.5 在 63 个一致性样张里失败 7 个 |
| **只出第一个 tile** | 静默成功，得到一张 512×512 的原图左上角 | ffmpeg 7.1 对 iPhone 式网格（外部实测）；9.1 的 tiled HEIF 支持就是补这个 |
| **方向不对** | 竖拍照片躺着出来 | **7.1 和 9.1 都不读 `irot`**（实测 C008：irot=90，输出仍是 1280×720） |

一致性样张（`nokiatech/heif_conformance`，63 个）实测通过数：

| 工具 | 通过 | 失败的形态 |
|---|---|---|
| ffmpeg 7.1.5（trixie） | 56/63 | 嵌套网格、ipp 组合、多层 |
| ffmpeg 9.1（开发机） | 61/63 | 多层、带 EXIF 的边角形态 |
| heif-convert 1.23 | 45/63 | 图像**序列**、多层、非 HEVC 解码（这些我们本来就不收） |

**所以 HEIC 不交给 ffmpeg 解码**：先 `heif-convert` 解成一张普通 JPEG（libheif 是参考实现，
网格、`irot`、alpha 都对），ffmpeg 只做缩图。`-map 0:v:0` 仍然保留——HEIC 里主图、内嵌缩略、
alpha 各占一条流，`-map 0:v` 会把它们全映进同一个 jpg，image2 报
`Cannot write more than one file with the same name` 并以非 0 退出。

### heif-convert 的两个细节

- **它会把文件里所有顶层图像都写出来**：`x.jpg`、`x-1.jpg`、`x-2.jpg`…，网格的每个 tile
  一个文件，拼好的主图也在其中，**主图不一定排第一**。`HeifPreDecoder` 按**面积**取最大的
  那张（拼好的网格必然比 tile 和缩略图大），面积相同按文件名，保证同样的输入每次挑到同一张。
- **alpha 会丢**：输出 JPEG 没有透明通道，透明区域被拍平。照片类内容不受影响。

### 实测（在 trixie-slim 容器里按代码里的顺序跑）

| 输入 | 选中 | preview | thumb |
|---|---|---|---|
| `libheif/examples/example.heic`（1280×854） | `-1` | 1280×854 | 400×266 |
| 一致性 `C007`（2×2 网格，每张 1280×720） | `-5`（2560×1440 合成图） | 1280×720 | 400×226 |
| 一致性 `C025`（3×2 网格，共 384×144） | `-11`（合成图） | 384×144 | 384×144（不放大） |

同一套顺序在 Windows 开发机上（libheif 1.23.7 + ffmpeg 9.1）复跑，结果一致：

| 输入 | 输出几个 | 选中 | preview | thumb |
|---|---|---|---|---|
| `example.heic` | 2 | `-1`（两张同尺寸，按文件名兜底） | 1280×854 | 400×266 |
| `rainbow-451x461.heic` | 1 | 唯一一张 | 451×462 | 400×408 |
| `with-alpha-512x512.heic` | 1 | 唯一一张（alpha 被拍平） | 512×512 | 400×400 |

`example.heic` 解出两张**同尺寸**的图（主图 + 一个派生项），面积分不出胜负，按文件名取 `-1`。
真实照片里拼好的主图面积最大，不会被 tie-break 影响；这里只说明一件事：**别按序号取第一张**，
序号只保证同样输入挑到同一张，不代表主次。

### 降级：没装 heif-convert 的时候

CI 和刚克隆下来的开发机没有这个 CLI（Windows 上要手动装，见前面那节），此时
`HeifPreDecoder.available() == false`，HEIC 直接交给 ffmpeg：能出图，但可能缺块或躺倒。
这是有意的——不让"没装 libheif"变成"开发环境跑不起来"。生产镜像和这台开发机都装了，
走的是正确路径；降级只影响"能不能看出问题"，不影响 JPG/PNG。

### 还没验证的

- **真机 iPhone 原图一张都没有过手**。上面用的是 libheif 的示例和 HEIF 一致性样张，
  网格/旋转的结论来自它们加上外部实测报告。拿一张 iPhone 直出的 `.heic` 跑一遍就能定案。
- `primary` 与另一张同尺寸图像并存时（只在合成的"多派生项"文件里出现），按面积挑可能挑错。

## 怎么确认它真的能转

```bash
./gradlew :server:infrastructure:test --tests "*HeifPreDecoder*" --tests "*FfmpegVariantDeriver*"
```

- `FfmpegVariantDeriverTest`（7 条，真调 ffmpeg）：横图/竖图缩放、小图不放大、
  多流输入只取第一流、adopt 后临时区为空、坏图不留半成品、`cleanTemp` 只删过期的、
  ffmpeg 不在时立刻抛。找不到 ffmpeg 就整类跳过（`assumeTrue`），CI 不会红。
- `HeifPreDecoderTest`（5 条）：前 4 条不需要 libheif（多张输出挑面积最大的、面积相同
  按文件名、非 HEIC 不介入、没装工具不介入），第 5 条**真 fork 一次 `heif-convert`**，
  解 `src/test/resources/images/rainbow-451x461.heic`（7KB），断言解出 451×~462。
  本机没装工具就 `assumeTrue` 跳过，所以这条在 CI 上不跑、在这台开发机上跑。

手工复现（`\,` 是 ffmpeg 滤镜图自己的逗号转义）：

```bash
# 1. HEIC 先解成 JPEG（多张时取面积最大的）
heif-convert -q 92 src.heic /tmp/x.heif.jpg && ls /tmp/x.heif*.jpg
# 2. 再缩两档
ffmpeg -hide_banner -nostdin -loglevel error -y -threads 1 -i /tmp/x.heif.jpg \
  -map 0:v:0 -vf "scale=min(1280\,iw):-2" -q:v 4 preview.jpg \
  -map 0:v:0 -vf "scale=min(400\,iw):-2"  -q:v 5 thumb.jpg
```

## 已知取舍

- **两档是两次解码**（各自独立 filter graph），不是 `filter_complex split`。
  9 张图多解一次 2000px 的图几十毫秒，换命令里没有第二层转义——出错时报的是
  能看懂的那句，而不是 `Invalid argument`。
- **`-threads 1`**：ffmpeg 默认会按核数开线程，低内存容器里一张 4000px 的图
  能把内存吃到换页。串行也符合"异步补生成"的定位。
- **HEIC 是两步**，比 JPG 多一次解码 + 一次落盘。中间 JPEG 质量取 92（后面还要再编码两档，
  这里先掉画质等于掉两次）。
