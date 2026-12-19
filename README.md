# Harnel

在 Android 手机上本地运行 `dsh`（DeepSeek Harness）的 Linux 容器应用。

Harnel 把一套 Ubuntu 24.04 arm64 运行环境（Node 26 + dsh + Python 3.12 及常用工具）打进 APK，首次启动只需解包即可使用；容器通过 `proot` 运行，无需 root，dsh 的 Web 界面在本地 `9120` 端口提供，由应用内 WebView 加载。

> 当前版本：**1.0.0**（versionCode 39），仅支持 **arm64-v8a**，Android 9+（minSdk 28）。

---

## 功能概览

- **开箱即用**：内置 rootfs 镜像，首次安装无需联网下载依赖（与模型对话需联网）
- **本地容器**：proot + Ubuntu 24.04 arm64，免 root
- **三档可选**：Lite / Standard / Pro 包名不同，可同机并存
- **双向共享**：手机 `/storage/emulated/0/Harnel` 映射为容器 `/root`，与 dsh 工作区读写同一份文件夹
- **会话保活**：后台服务维持容器常驻，仅在打开外部授权页时显示通知提醒
- **附件打开**：对话中生成的文件可一键交给系统应用打开
- **诊断页**：查看运行日志、环境状态、快速重装

---

## 三档版本

| 档位 | 包名 | APK 体积 | 定位 | 预装能力 |
|---|---|---|---|---|
| **Lite** | `com.hermes.mobile.lite` | 约 507 MB | 基础版 | 终端工具、Node、Python、表格/文档/PDF 处理、图表、图片（pillow 脚本处理） |
| **Standard** | `com.hermes.mobile.standard` | 约 899 MB | 全能版 | Lite 全部 + ffmpeg 视频剪辑 + ImageMagick 图片命令行处理 + Playwright/Chromium 无头浏览器 |
| **Pro** | `com.hermes.mobile.pro` | 约 1454 MB | 完整版 | Standard 全部 + gcc/g++/cmake 编译链 + httpx/bs4/pyyaml + 安卓开发链（JDK 17、aapt2、android.jar、d8、apksigner、kotlinc） |

### 各档预装环境

**三档共有**

- Ubuntu 24.04 基础系统、dpkg/apt、tar/gzip/xz/zip/unzip、git、curl、wget、ssh、openssl、jq、rsync、ripgrep、sqlite3、lsof、psmisc、file、less、vim.basic、文泉驿中文字体
- Node.js 26.15 + npm + pnpm + `@deepseek-ai/dsh`
- Python 3.12 + pip + pandas / numpy / matplotlib / pillow / lxml / requests / python-docx / python-pptx / openpyxl / xlsxwriter
- poppler（pdftotext、pdftoppm 等 PDF 工具）
- `.bashrc` 已关闭分页器（`PAGER=cat` 等），避免 Agent 命令卡在 less

**Standard 及以上**

- ffmpeg / ffprobe（视频剪辑、转码、抽帧、压缩）
- ImageMagick 6（`convert` / `mogrify` / `identify` 等命令行图片处理）
- Playwright 1.66 + Chromium headless shell

**仅 Pro**

- 编译工具链：gcc / g++ / binutils / pkg-config / make / cmake
- Python 网页库：bs4 / httpx / pyyaml
- 完整 Chromium
- 安卓开发链：
  - JDK 17 headless（`/usr/lib/jvm/java-17-openjdk-arm64`）
  - aapt2 / aapt / aidl / zipalign / adb / fastboot（静态 aarch64，来自 `lzhiyong/android-sdk-tools`，Apache-2.0）
  - android.jar（platform 35，位于 `/opt/android/platforms/android-35`）
  - d8.jar / apksigner.jar（`/opt/android/build-tools-lib`）
  - Kotlin 编译器 2.1.0（`/opt/android/kotlinc`）
  - Gradle 的 aapt2 覆盖配置已写入 `/root/.gradle/gradle.properties`
  - 环境变量已写入 `/root/.bashrc`（`JAVA_HOME`、`ANDROID_HOME`、`PATH`）

---

## 工作原理

1. `MainActivity` 启动后检查「安装标记 + 引擎服务状态」
2. 首次启动进入 `SetupScreen`：调用 `RootfsInstaller` 解包内置镜像 `assets/rootfs/arm64-v8a.img` 到应用私有目录，并生成 `/root/workspace` 等目录
3. `EngineService`（前台服务）通过 `ProotLauncher` 启动容器内的 `dsh` 服务，监听本地 `127.0.0.1:9120`
4. 服务就绪后主界面用 WebView 加载该地址，并注入页面高度适配
5. 安装所需的 rootfs、Node、dsh 与 Office 组件全部内置在 APK 中，不依赖联网安装

```
APK
├── assets/rootfs/arm64-v8a.img   三档各自预置的 rootfs 镜像（tar.gz）
├── assets/agent/arm64-v8a.agent  内置 Agent 包
├── assets/office/arm64-v8a.img   内置 Office 文档运行环境
├── assets/proot/arm64-v8a/       proot 及 loader、talloc、libandroid-shmem
└── assets/runtime/               libatomic 等运行库补丁
```

### 容器目录映射

| 安卓侧 | 容器内 |
|---|---|
| `/storage/emulated/0/Harnel` | `/root`（共享目录） |
| `/dev`、`/proc`、`/sys` | 同名 bind |
| 镜像内部 `/root/.dsh` | 嵌套 bind 回 `/root/.dsh` |

---

## 项目结构

```
hermel/
├── app/                              安卓应用模块
│   ├── build.gradle.kts              构建配置（三档 flavor、版本号、签名、ABI）
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── assets/               预装资产（agent / office / proot / runtime）
│       │   ├── java/com/hermes/mobile/
│       │   │   ├── MainActivity.kt   主界面：WebView + 启动流程
│       │   │   ├── HermesApplication.kt
│       │   │   ├── AppTier.kt        当前档位信息
│       │   │   ├── feature/
│       │   │   │   ├── setup/        安装引导页（SetupScreen / SetupViewModel）
│       │   │   │   └── diagnostics/  诊断页
│       │   │   ├── runtime/          容器与引擎
│       │   │   │   ├── ProotLauncher.kt      容器启动、EngineConfig
│       │   │   │   ├── RootfsInstaller.kt    解包内置镜像、安装 Agent
│       │   │   │   ├── RootfsBundle.kt       APK 内置镜像读取
│       │   │   │   ├── DshServer.kt          本地 Web 服务探测
│       │   │   │   ├── EngineService.kt      前台服务
│       │   │   │   ├── EngineState.kt        引擎状态
│       │   │   │   ├── AgentInstaller.kt     Agent 包安装
│       │   │   │   ├── ProotBootstrap.kt     proot 与 ABI
│       │   │   │   ├── RuntimePaths.kt       各路径定义
│       │   │   │   ├── RuntimeLogger.kt      日志
│       │   │   │   └── NetworkConfig.kt      网络辅助
│       │   │   └── ui/               Compose 组件、主题、启动门页
│       │   └── res/                  资源与三档图标
│       ├── lite/  standard/  pro/    各档 flavor 资源与 rootfs 镜像
├── dist/                             发布产物（当前版本 APK）
├── tools/                            镜像构建脚本
│   └── offline-integrate.py          离线把依赖包与安卓工具直接合入镜像
├── gradle/                           Gradle Wrapper
├── build.gradle.kts / settings.gradle.kts / gradle.properties / local.properties
├── .gitignore
└── README.md
```

---

## 构建

### 环境要求

| 项 | 版本 |
|---|---|
| JDK | 17 |
| Gradle | 9.9.4（通过 wrapper 自动获取，已配置腾讯云镜像） |
| Android SDK | compileSdk 37 / build-tools 37.0.0 |
| 目标 ABI | arm64-v8a |

### 命令

```bash
# 三档 release
./gradlew :app:assembleLiteRelease :app:assembleStandardRelease :app:assembleProRelease

# 单档
./gradlew :app:assembleProRelease
```

产物路径：

```
app/build/outputs/apk/lite/release/app-lite-arm64-v8a-release.apk
app/build/outputs/apk/standard/release/app-standard-arm64-v8a-release.apk
app/build/outputs/apk/pro/release/app-pro-arm64-v8a-release.apk
```

### 签名

仓库中不保存签名证书与口令。需要签名时，自行在根目录放置 `keystore.properties`（`storeFile` / `storePassword` / `keyAlias` / `keyPassword`）及对应 `.jks` 文件；文件缺失时 release 仍可构建，只是不签名。

### 修改版本号

编辑 `app/build.gradle.kts` 的 `defaultConfig`：

```kotlin
versionCode = 39
versionName = "1.0.0"
```

---

## 镜像与预装环境

### 已有镜像直接扩容（无需设备）

`tools/offline-integrate.py` 从 Ubuntu 官方/镜像源下载 arm64 `.deb`，解析依赖后直接写入 rootfs tar：

```bash
python tools/offline-integrate.py resolve pro    # 只看依赖清单与体积
python tools/offline-integrate.py fetch pro      # 下载 deb 与安卓工具包到缓存
python tools/offline-integrate.py build pro      # 生成新的 app/src/pro/assets/rootfs/arm64-v8a.img
```

- 缓存目录：`%TEMP%\harnel-offline\`（含原始镜像备份 `backup\`）
- 脚本会自动处理：覆盖原文件、补 postinst 才会生成的软链（gcc/g++/convert/blas/kotlinc 等）、生成 Java cacerts、追加 `.bashrc` 与 Gradle 配置
- 输出使用 GNU tar 格式（`TarGzExtractor` 兼容），避免 PAX 长路径扩展头
- 每次构建结束会打印关键路径校验结果

---

## 发布

### 产物命名

```
dist/harnel-lite-1.0.0-arm64-release.apk
dist/harnel-standard-1.0.0-arm64-release.apk
dist/harnel-pro-1.0.0-arm64-release.apk
```