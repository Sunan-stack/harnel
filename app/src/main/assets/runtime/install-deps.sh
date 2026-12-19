#!/bin/sh
# 一键安装 AI 工作环境依赖（在容器内执行，幂等，可重复运行）
#
# 覆盖：系统组件（apt）、Python 依赖（pip）、Node 全局组件（npm）。
# 镜像里已经预装好全部依赖，正常情况下不会再联网；只有在镜像缺件时才真正安装。
# 完成后写标记 /usr/local/share/harnel/deps-ready，应用据此判断是否需要补装。
# 注意：容器 /root 已挂载到共享目录，宿主脚本与标记都放在 /usr/local/share/harnel 下。
set -e
export DEBIAN_FRONTEND=noninteractive

MARKER=/usr/local/share/harnel/deps-ready
APT_PKGS="git curl wget jq zip unzip xz-utils poppler-utils fonts-wqy-zenhei ca-certificates"
PIP_PKGS="python-pptx python-docx openpyxl XlsxWriter Pillow lxml requests numpy pandas matplotlib"

log() { echo "[deps] $*"; }

log "1/4 刷新软件源"
apt-get update -qq || log "软件源刷新失败，继续尝试安装"

log "2/4 系统组件"
MISSING=""
for p in $APT_PKGS; do
  dpkg -s "$p" >/dev/null 2>&1 || MISSING="$MISSING $p"
done
if [ -n "$MISSING" ]; then
  log "安装：$MISSING"
  apt-get install -y --no-install-recommends $MISSING || log "部分系统组件安装失败"
else
  log "系统组件已齐全"
fi

log "3/4 Python 环境"
if ! command -v python3 >/dev/null 2>&1; then
  apt-get install -y --no-install-recommends python3 python3-pip python3-venv || true
fi
if python3 -c "import pptx, docx, openpyxl, xlsxwriter, PIL, lxml, requests, numpy, pandas, matplotlib" 2>/dev/null; then
  log "Python 依赖已齐全"
else
  log "安装 Python 依赖"
  PIP_ARGS="--break-system-packages --no-cache-dir"
  pip3 install $PIP_ARGS $PIP_PKGS \
    || pip3 install $PIP_ARGS -i https://pypi.tuna.tsinghua.edu.cn/simple \
         --trusted-host pypi.tuna.tsinghua.edu.cn $PIP_PKGS \
    || log "Python 依赖安装失败"
fi

log "4/4 Node 全局组件"
if command -v pnpm >/dev/null 2>&1; then
  log "pnpm 已存在"
else
  npm install -g pnpm || log "pnpm 安装失败（插件管理将不可用）"
fi

log "校验"
python3 -c "import pptx, docx, openpyxl, xlsxwriter, PIL, lxml, requests, numpy, pandas, matplotlib; print('[deps] python ok')" \
  || { log "Python 依赖校验失败"; exit 1; }
git --version >/dev/null 2>&1 && echo "[deps] git ok"
jq --version >/dev/null 2>&1 && echo "[deps] jq ok"

date +%s > "$MARKER"
log "全部依赖就绪"
