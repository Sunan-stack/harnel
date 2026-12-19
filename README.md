# Harnel

在 Android 手机上本地运行 dsh（DeepSeek Harness）的 Linux 容器应用。

内置 Ubuntu 24.04 arm64 运行环境，通过 proot 运行，无需 root；dsh 的 Web 界面在本地 `9120` 端口提供，由应用内 WebView 加载。

> 当前版本：1.0.0，仅支持 arm64-v8a，Android 9+。

## 下载

前往 [Releases](https://github.com/Sunan-stack/harnel/releases) 下载 APK：

| 档位 | 说明 |
|---|---|
| Lite | 基础版：终端、Node、Python、Office / PDF 处理 |
| Standard | 增加 ffmpeg、ImageMagick、Playwright / Chromium |
| Pro | 增加 gcc / g++ / cmake 编译链与安卓开发工具链 |

三档包名不同，可同机并存。

## 功能

- 开箱即用：内置运行环境，首次启动解包即可使用
- 本地容器：proot + Ubuntu 24.04 arm64，免 root
- 目录共享：手机 `Harnel` 目录与容器 `/root` 互通
- 后台保活：容器常驻后台运行
- 诊断页：查看日志、环境状态与快速重装

## 构建

需要 JDK 17、Android SDK（compileSdk 37）。签名证书与 rootfs 镜像不包含在仓库中，需自行准备。

```bash
./gradlew :app:assembleLiteRelease :app:assembleStandardRelease :app:assembleProRelease
```
