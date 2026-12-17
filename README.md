# 堆顶频谱 ReactorWall

一个把**系统正在播放的声音**实时变成柱阵的 Android 动态壁纸。纯 OpenGL ES 2.0 手写着色器，没有 Gradle、没有第三方依赖、不申请网络权限。

- 包名：`com.az3.reactorwall`
- minSdk 29（Android 10）／targetSdk 34
- 语言：Java 11 + GLSL ES 1.00
- 当前版本：v8.70（versionCode 150）

## 它长什么样

两套主形态，各自独立存档、互不影响：

| 形态 | 说明 |
|---|---|
| 圆盘同心环 | 一层层同心圈，低频先站起来再往外推。四种风格：针状穹顶 / 方块阶梯 / 香槟金柱林 / 古铜金穹顶 |
| 网格方阵 | 铺满整屏的方格柱林，七档机位（斜俯 40°、低斜 20°、俯视 90°、掠地 12°、中高 62°、对角 36°、远眺 26°），可选「铺满」自动把格子铺到视野尽头（约 17600 格）并叠一层距离雾 |

网格形态额外有：四种分布（由内向外 / 由外向内 / 尖刺 / 纯尖刺）、柱粗、留缝、网格专属光环，以及六项「趣味」——点击涟漪、低频点头、棋盘翻面、雷达扫描、踩点闪顶、点按弹刺。

**尖刺系统**：最多 100 根同时存在，频率 2~100 根/秒可调，可限制「只在屏幕内生成」把落点收到中间 55%，也可以点一下屏幕当场冒一根。每根刺都带一道从脚下扩散的光环，环的寿命跟着那根刺一起结束。

## 声音从哪来

| 通道 | 需要什么 | 备注 |
|---|---|---|
| 内部音频（录屏） | 系统投屏授权一次 | 免 root，锁屏/重启后需重新授权 |
| 麦克风 | RECORD_AUDIO | 外放场景够用 |
| 本地音乐 | 选一个音频文件 | 不经过系统混音，直接解码喂 FFT |
| 整机混音（REMOTE_SUBMIX） | root + Magisk 模块 | 免每次授权，`module/` 就是那个模块 |

频谱链路：PCM → 加窗 → 1024 点基二 FFT → 8 段能量 → AGC/绝对 dB → `AudioHub` 静态数组 → 渲染线程每帧无分配快照。`test/` 里有这是条链的回归网（逐位对比 + 微基准），只依赖 JDK，任何机器都能跑。

## 构建

不需要 Gradle，`build.sh` 直接调 SDK 命令行工具：

```bash
export ANDROID_HOME=/path/to/android-sdk      # 需要 build-tools 34.0.0 与 platforms/android-34
export JAVA_HOME=/path/to/jdk-17
./build.sh                                     # -> dist/ReactorWall-v<ver>.apk
```

流程：`aapt2 compile` → `aapt2 link` → `javac --release 11` → `d8` → 把 `classes.dex` 追加进 APK → `zipalign` → `apksigner`（v1/v2/v3）。

版本号的唯一真源是 `module/module.prop` 的 `version` / `versionCode`，`build.sh` 从那里读，避免「文件名和 APK 里的版本对不上」。

**签名**：`build.sh` 从 `keystore/signing.properties` 读口令（该文件与所有 `*.jks` 都在 `.gitignore` 里，不会进仓库）：

```properties
KS_PASS=你的口令
```

没有这个文件时构建会直接报错退出，而不是偷偷用默认口令签一个包。

商店版（去掉系统级权限、换包名）用：

```bash
./build.sh --flavor store --pkg io.github.you.reactorwall
```

它只差三处：`BuildFlags.ENABLE_SYSTEM_AUDIO = false`、清单过滤掉 `CAPTURE_AUDIO_OUTPUT` / `FOREGROUND_SERVICE_MEDIA_PROJECTION`、包名与签名换成你自己的。**要上架请务必换掉包名和签名**，否则会被判仿冒。

## 目录

```
app/src/main/java/com/az3/reactorwall/   约 10000 行，19 个类
  Scene.java                 渲染全部：几何、着色器、机位、尖刺、光环（~1860 行，改动风险最高）
  MainActivity.java          控制台 ①~⑤、配色面板、自检（~4180 行，纯 UI 拼接）
  ReactorWallpaperService    壁纸生命周期、GL 线程、触摸
  AudioCaptureService.java   麦克风 / 特权混音 / 录屏三条通道
  LocalMusic / LocalEngine   本地音乐解码与静默驱动
  Fft.java                   加窗、FFT、段能量、AGC
  AudioHub.java              跨线程能量交换（静态 + volatile）
  Prefs / Params             键名、默认值、迁移、每帧参数快照
  *CardView.java             三个自绘选择卡
app/src/main/res/            图标与资源
build.sh                     整套构建链
module/                      Magisk / priv-app 模块（把 APK 装进 /system/priv-app 并白名单系统音频权限）
test/                        FFT 回归网（JDK 直接跑）
docs/代码导读.md              按数据流读源码的入口，建议先看这个
docs/开发日志.md              v2.1 到 v8.70 的逐版记录，包含每次为什么改、哪些方案被否掉
preview_render.py            离屏渲染预览图的小工具（需要 EGL）
```

## 一些实现取舍

- **顶点只传 7 个 float**（28 字节）：`aBase`、`aMisc`、`aSize2`，几个 0~1 的小整数（面向编号、棋盘奇偶等）被打包进一个 float，着色器用 `floor` 逐位拆回来。铺满档的顶点内存从 32.9MB 降到 17.7MB。
- **几何流式上传**：固定 4096 顶点的中转缓冲 + `glBufferSubData` 分段灌，VBO 只 `glGenBuffers` 一次原地复用，不再每次重建几十 MB 的 DirectByteBuffer。
- **每帧零分配**：`draw()` 热路径上没有一个 `new`，数组全部预分配。
- **尖刺上传紧凑化**：只把还在飞的刺压到数组前部，用 `uSpikeN` 让着色器提前 `break`，不空跑 100 次。
- **三档帧率**：省电 30 / 均衡 45 / 极致 60，靠 `eglSwapInterval` 与 nanoTime 累积对齐，不用 `Thread.sleep` 硬等。

## 隐私

- 清单里**没有 `INTERNET` 权限**，App 无法联网，也没有任何统计/上报代码。
- 音频只在内存里算频谱，不落盘、不外传；本地音乐只读取用户选中的那一个文件。
- root 相关功能只在本机执行 `su` 探测与装模块，不做其他事。

## 已知限制

- 着色器是 Java 字符串手拼的，改一个引号可能编译通过但整屏黑；改动后请用真机或离屏 EGL 验证。
- `MainActivity` 一个类四千多行，是历史包袱，欢迎拆。
- 极端组合（铺满 17600 格 + 尖刺 100 根/秒 + 极致 60fps）在低端机上会掉帧。

## 灵感来源

这个项目的出发点来自 B 站 UP 主 **Distorted_W** 的一条视频：

> 《【神人项目】基于切尔诺贝利反应堆堆芯控制棒的音频可视化项目》
> bilibili.com/video/BV1CeYR65Evf（2026-09-12）

他用「反应堆控制棒阵列 + 实时频谱」做了一个网页作品，那一眼就是这套观感的起点。本仓库只借这个想法本身：Android 动态壁纸实现、GLSL 着色器、FFT 音频链路、界面与交互，全部为本工程独立编写，与原项目没有任何代码关系。特此署名，谢谢原作者。

## 许可

MIT，见 [LICENSE](LICENSE)。仅供学习与研究；用到的系统级音频权限在部分机型/系统版本上行为不一致，请以自己设备实测为准。