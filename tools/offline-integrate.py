# -*- coding: utf-8 -*-
"""离线把 apt 包与 Android 工具打进 Harnel 的 arm64 rootfs 镜像。
用法：
  python harnel-offline.py resolve lite|standard|pro      只解析依赖，打印清单与体积
  python harnel-offline.py fetch lite|standard|pro        下载 .deb 与工具压缩包到缓存
  python harnel-offline.py build lite|standard|pro        生成新的 arm64-v8a.img
"""
import os, sys, gzip, json, hashlib, io, tarfile, re, subprocess, shutil, time, urllib.request

CACHE = os.path.join(os.environ["TEMP"], "harnel-offline")
os.makedirs(CACHE, exist_ok=True)

MIRROR = "https://mirrors.tuna.tsinghua.edu.cn/ubuntu-ports"
SUITES = ["noble", "noble-updates", "noble-security"]
COMPS = ["main", "universe"]
ARCH = "arm64"

TIERS = {
    "lite": ["unzip", "file", "sqlite3", "ripgrep", "rsync", "lsof", "psmisc"],
    "standard": ["unzip", "file", "sqlite3", "ripgrep", "rsync", "lsof", "psmisc",
                 "ffmpeg", "imagemagick"],
    "pro": ["unzip", "file", "sqlite3", "ripgrep", "rsync", "lsof", "psmisc",
            "ffmpeg", "imagemagick",
            "python3-bs4", "python3-httpx", "python3-yaml",
            "gcc", "g++", "binutils", "pkg-config", "make",
            "openjdk-17-jdk-headless"],
}

IMAGES = {
    "lite": r"e:\hermel\app\src\lite\assets\rootfs\arm64-v8a.img",
    "standard": r"e:\hermel\app\src\standard\assets\rootfs\arm64-v8a.img",
    "pro": r"e:\hermel\app\src\pro\assets\rootfs\arm64-v8a.img",
}


def log(*a):
    print(*a, flush=True)


def fetch(url, dest):
    if os.path.exists(dest) and os.path.getsize(dest) > 0:
        return
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    tmp = dest + ".part"
    for attempt in range(3):
        r = subprocess.run(["curl.exe", "-sL", "--fail", "-m", "600", "-o", tmp, url])
        if r.returncode == 0 and os.path.exists(tmp) and os.path.getsize(tmp) > 0:
            os.replace(tmp, dest)
            return
        time.sleep(2)
    raise RuntimeError("download failed: " + url)


def load_indexes(refresh=False):
    db = {}
    for suite in SUITES:
        for comp in COMPS:
            name = f"Packages_{suite}_{comp}.gz"
            dest = os.path.join(CACHE, "idx", name)
            if refresh and os.path.exists(dest):
                os.remove(dest)
            fetch(f"{MIRROR}/dists/{suite}/{comp}/binary-{ARCH}/Packages.gz", dest)
            with gzip.open(dest, "rt", encoding="utf-8", errors="replace") as f:
                stanza = []
                for line in f:
                    line = line.rstrip("\n")
                    if not line:
                        if stanza:
                            rec = parse_stanza(stanza, suite)
                            if rec:
                                prev = db.get(rec["name"])
                                if prev is None or vercmp(rec["version"], prev["version"]) > 0:
                                    db[rec["name"]] = rec
                            stanza = []
                    else:
                        stanza.append(line)
                if stanza:
                    rec = parse_stanza(stanza, suite)
                    if rec:
                        prev = db.get(rec["name"])
                        if prev is None or vercmp(rec["version"], prev["version"]) > 0:
                            db[rec["name"]] = rec
    return db


def parse_stanza(lines, suite):
    rec = {"suite": suite}
    key = None
    for l in lines:
        if l[0] in " \t" and key:
            rec[key] += "\n" + l.strip()
            continue
        if ":" not in l:
            continue
        k, v = l.split(":", 1)
        key = k.strip()
        rec[key] = v.strip()
    name = rec.get("Package")
    if not name:
        return None
    return {
        "name": name,
        "version": rec.get("Version", ""),
        "filename": rec.get("Filename", ""),
        "size": int(rec.get("Size", "0") or 0),
        "sha256": rec.get("SHA256", ""),
        "depends": rec.get("Depends", ""),
        "pre_depends": rec.get("Pre-Depends", ""),
        "provides": rec.get("Provides", ""),
        "suite": suite,
        "section": rec.get("Section", ""),
    }


def vercmp(a, b):
    """简化 dpkg 版本比较"""
    def split(v):
        epoch = 0
        if ":" in v:
            e, v = v.split(":", 1)
            epoch = int(e) if e.isdigit() else 0
        if "-" in v:
            up, rev = v.rsplit("-", 1)
        else:
            up, rev = v, ""
        return epoch, up, rev

    def cmp_part(x, y):
        def token(s):
            return re.findall(r"\d+|[a-zA-Z~]+|[^a-zA-Z\d~]+", s)
        tx, ty = token(x), token(y)
        for i in range(max(len(tx), len(ty))):
            a = tx[i] if i < len(tx) else ""
            b = ty[i] if i < len(ty) else ""
            if a == b:
                continue
            if a == "":
                return -1 if b != "~" else 1
            if b == "":
                return 1 if a != "~" else -1
            if a.isdigit() and b.isdigit():
                if int(a) != int(b):
                    return 1 if int(a) > int(b) else -1
            else:
                # ~ 小于任何字符
                if a == "~":
                    return -1
                if b == "~":
                    return 1
                return 1 if a > b else -1
        return 0

    ea, ua, ra = split(a)
    eb, ub, rb = split(b)
    if ea != eb:
        return 1 if ea > eb else -1
    c = cmp_part(ua, ub)
    if c:
        return c
    return cmp_part(ra, rb)


def build_provides(db):
    prov = {}
    for name, rec in db.items():
        for p in rec["provides"].split(","):
            p = p.strip()
            if not p:
                continue
            pname = re.split(r"[\s(:]", p)[0]
            if pname and pname not in prov:
                prov[pname] = name
    return prov


class Resolver:
    def __init__(self, db):
        self.db = db
        self.provides = build_provides(db)
        self.selected = {}

    def resolve_name(self, name):
        name = name.strip()
        name = name.split(":")[0]
        if name in self.db:
            return name
        if name in self.provides:
            return self.provides[name]
        return None

    def resolve(self, targets):
        todo = list(targets)
        missing = []
        while todo:
            t = todo.pop()
            real = self.resolve_name(t)
            if not real:
                missing.append(t)
                continue
            if real in self.selected:
                continue
            rec = self.db[real]
            self.selected[real] = rec
            for field in ("pre_depends", "depends"):
                for group in rec[field].split(","):
                    group = group.strip()
                    if not group:
                        continue
                    alts = [a.strip() for a in group.split("|")]
                    pick = None
                    for a in alts:
                        a = re.sub(r"\(.*?\)|\[.*?\]|<.*?>", "", a).strip()
                        if not a:
                            continue
                        real2 = self.resolve_name(a)
                        if real2:
                            pick = real2
                            break
                    if pick:
                        if pick not in self.selected:
                            todo.append(pick)
                    else:
                        missing.append(alts[0])
        return self.selected, missing


EXTRA_URLS = {
    "sdk-tools.zip": "https://github.com/lzhiyong/android-sdk-tools/releases/download/35.0.2/android-sdk-tools-static-aarch64.zip",
    "platform-35.zip": "https://dl.google.com/android/repository/platform-35_r01.zip",
    "build-tools-35.zip": "https://dl.google.com/android/repository/build-tools_r35_linux.zip",
    "kotlin-2.1.0.zip": "https://gh-proxy.com/https://github.com/JetBrains/kotlin/releases/download/v2.1.0/kotlin-compiler-2.1.0.zip",
}


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            b = f.read(1 << 20)
            if not b:
                break
            h.update(b)
    return h.hexdigest()


def cmd_fetch(tier):
    db = load_indexes()
    sel, missing = Resolver(db).resolve(TIERS[tier])
    if missing:
        log("MISSING:", sorted(set(missing))[:20])
    deb_dir = os.path.join(CACHE, "debs")
    os.makedirs(deb_dir, exist_ok=True)
    n = len(sel)
    items = sorted(sel.items())

    def one(item):
        name, p = item
        dest = os.path.join(deb_dir, os.path.basename(p["filename"]))
        if not os.path.exists(dest) or os.path.getsize(dest) != p["size"]:
            fetch(MIRROR + "/" + p["filename"], dest)
        if p["sha256"] and sha256_file(dest) != p["sha256"]:
            raise RuntimeError("sha256 mismatch: " + name)
        return True

    from concurrent.futures import ThreadPoolExecutor
    done = 0
    with ThreadPoolExecutor(max_workers=12) as ex:
        for _ in ex.map(one, items):
            done += 1
            if done % 50 == 0 or done == n:
                log(f"  deb {done}/{n}")
    if tier == "pro":
        for fname, url in EXTRA_URLS.items():
            dest = os.path.join(CACHE, "extra", fname)
            if not os.path.exists(dest) or os.path.getsize(dest) < 1000:
                log("fetch", fname)
                fetch(url, dest)
        # 校验 zip 完整性
        import zipfile
        for fname in EXTRA_URLS:
            p = os.path.join(CACHE, "extra", fname)
            with zipfile.ZipFile(p) as z:
                bad = z.testzip()
                if bad:
                    raise RuntimeError(f"corrupt zip {fname}: {bad}")
            log("  ok", fname, f"{os.path.getsize(p)/1048576:.1f} MB")
    log("fetch done", tier, "packages", n)


def cmd_listzip(name):
    import zipfile
    p = os.path.join(CACHE, "extra", name)
    with zipfile.ZipFile(p) as z:
        names = z.namelist()
        log("entries:", len(names))
        for n in names[:60]:
            info = z.getinfo(n)
            mode = info.external_attr >> 16
            log(f"  {n}  {info.file_size}  mode={oct(mode) if mode else '-'}")


def ar_members(data):
    if not data.startswith(b"!<arch>\n"):
        raise ValueError("not an ar archive")
    pos = 8
    out = []
    while pos + 60 <= len(data):
        hdr = data[pos:pos + 60]
        name = hdr[0:16].decode("ascii", "replace").strip()
        size = int(hdr[48:58].decode("ascii").strip() or 0)
        start = pos + 60
        out.append((name.rstrip("/"), start, size))
        pos = start + size + (size % 2)
    return out


def open_deb_data(deb_path):
    data = open(deb_path, "rb").read()
    for name, off, size in ar_members(data):
        if name.startswith("data.tar"):
            blob = data[off:off + size]
            if name.endswith(".xz"):
                return tarfile.open(fileobj=io.BytesIO(blob), mode="r:xz")
            if name.endswith(".gz"):
                return tarfile.open(fileobj=io.BytesIO(blob), mode="r:gz")
            if name.endswith(".zst"):
                import compression.zstd as zstd
                return tarfile.open(fileobj=zstd.ZstdFile(io.BytesIO(blob), "rb"), mode="r|")
            return tarfile.open(fileobj=io.BytesIO(blob), mode="r:")
    raise ValueError("no data.tar in " + deb_path)


def canon(name):
    n = name
    while n.startswith("./"):
        n = n[2:]
    n = "/" + n
    while n.endswith("/") and len(n) > 1:
        n = n[:-1]
    return n


def tar_info(name, kind, mode=0o644, size=0, link=""):
    ti = tarfile.TarInfo(name if name.startswith("./") else "." + name)
    ti.mode = mode
    ti.uid = 0
    ti.gid = 0
    ti.uname = "root"
    ti.gname = "root"
    ti.mtime = int(time.time())
    if kind == "dir":
        ti.type = tarfile.DIRTYPE
        ti.mode = 0o755
    elif kind == "sym":
        ti.type = tarfile.SYMTYPE
        ti.linkname = link
        ti.mode = 0o777
    else:
        ti.type = tarfile.REGTYPE
        ti.size = size
    return ti


def gather_android_extras():
    """返回 (extras, symlinks)：extras 为 {path: (bytes, mode)}，并返回 aapt2 的最终路径"""
    import zipfile
    extra_dir = os.path.join(CACHE, "extra")
    files = {}  # path -> (bytes, mode)

    # 1) aarch64 sdk-tools: aapt2 / aapt / aidl / zipalign / adb / fastboot
    tools = ["aapt2", "aapt", "aidl", "zipalign", "adb", "fastboot"]
    with zipfile.ZipFile(os.path.join(extra_dir, "sdk-tools.zip")) as z:
        for info in z.infolist():
            base = os.path.basename(info.filename.rstrip("/"))
            if info.is_dir() or base not in tools:
                continue
            files["/opt/android/sdk-tools/" + base] = (z.read(info), 0o755)

    # 2) android.jar (platform 35)
    with zipfile.ZipFile(os.path.join(extra_dir, "platform-35.zip")) as z:
        cand = [i for i in z.infolist() if i.filename.endswith("/android.jar") or i.filename == "android.jar"]
        if not cand:
            raise RuntimeError("android.jar not found in platform zip")
        files["/opt/android/platforms/android-35/android.jar"] = (z.read(cand[0]), 0o644)

    # 3) d8 / apksigner jars
    with zipfile.ZipFile(os.path.join(extra_dir, "build-tools-35.zip")) as z:
        for info in z.infolist():
            base = os.path.basename(info.filename)
            if base in ("d8.jar", "apksigner.jar"):
                files["/opt/android/build-tools-lib/" + base] = (z.read(info), 0o644)

    # 4) kotlinc
    with zipfile.ZipFile(os.path.join(extra_dir, "kotlin-2.1.0.zip")) as z:
        for info in z.infolist():
            if info.is_dir():
                continue
            n = info.filename
            if n.startswith("./"):
                n = n[2:]
            if not n.startswith("kotlinc/"):
                continue
            mode = (info.external_attr >> 16) & 0x1FF
            if not mode:
                mode = 0o644
            if n.endswith("/") or n.endswith("/bin/kotlinc") or n.endswith("/bin/kotlin"):
                mode |= 0o755
            if ".." in n.split("/"):
                continue
            files["/opt/android/" + n] = (z.read(info), mode)

    return files


def collect_new_paths(deb_paths):
    paths = set()
    for dp in deb_paths:
        tf = open_deb_data(dp)
        try:
            for m in tf:
                paths.add(canon(m.name))
        finally:
            tf.close()
    return paths


def detect_deb_bins(deb_paths):
    """收集 deb 里的可执行文件与链接，返回路径集合（canonical）"""
    all_paths = set()
    for dp in deb_paths:
        tf = open_deb_data(dp)
        try:
            for m in tf:
                all_paths.add(canon(m.name))
        finally:
            tf.close()
    return all_paths


def make_jks_cacerts(pem_bytes, password="changeit"):
    """把系统 CA（PEM）转成 Java JKS truststore，等价于 ca-certificates-java 的 postinst 产物"""
    import base64, struct, hashlib
    certs = []
    for blob in re.findall(rb"-----BEGIN CERTIFICATE-----(.*?)-----END CERTIFICATE-----", pem_bytes, re.S):
        der = base64.b64decode(re.sub(rb"\s+", b"", blob))
        certs.append(der)
    out = bytearray()
    out += struct.pack(">II", 0xFEEDFEED, 2)
    out += struct.pack(">I", len(certs))
    ts = int(time.time() * 1000)
    for i, der in enumerate(certs):
        alias = f"ca-{i}".encode()
        out += struct.pack(">I", 2)  # trusted cert entry
        out += struct.pack(">H", len(alias)) + alias
        out += struct.pack(">q", ts)
        ctype = b"X.509"
        out += struct.pack(">H", len(ctype)) + ctype
        out += struct.pack(">I", len(der)) + der
    digest = hashlib.sha1(password.encode("utf-16-be") + b"Mighty Aphrodite" + bytes(out)).digest()
    out += digest
    return bytes(out), len(certs)


def cmd_build(tier):
    db = load_indexes()
    sel, missing = Resolver(db).resolve(TIERS[tier])
    deb_paths = [os.path.join(CACHE, "debs", os.path.basename(p["filename"])) for _, p in sorted(sel.items())]
    for dp in deb_paths:
        if not os.path.exists(dp):
            raise RuntimeError("missing deb: " + dp)
    img = IMAGES[tier]
    work = os.path.join(CACHE, "work")
    os.makedirs(work, exist_ok=True)
    new_img = os.path.join(work, tier + ".img.new")
    backup_dir = os.path.join(CACHE, "backup")
    os.makedirs(backup_dir, exist_ok=True)
    backup = os.path.join(backup_dir, tier + ".img")
    if not os.path.exists(backup):
        log("backup ->", backup)
        shutil.copy2(img, backup)
    src_img = backup

    log(f"[{tier}] scan {len(deb_paths)} debs ...")
    new_paths = collect_new_paths(deb_paths)
    extra_files = {}   # path -> (bytes, mode)
    symlinks = {}      # path -> target

    # .bashrc：保留原内容，追加分页器设置
    with tarfile.open(src_img, "r:gz") as t:
        bashrc = t.extractfile("./root/.bashrc").read().decode("utf-8", "replace")
    added = ""
    if "PAGER=cat" not in bashrc:
        added += "\n# 避免命令停在分页器里等待按键\nexport PAGER=cat\nexport GIT_PAGER=cat\nexport SYSTEMD_PAGER=cat\n"

    # imagemagick 的命令在 deb 里带 -im6.q16 后缀，正常由 postinst 建 alternatives，
    # 离线解包不会执行 postinst，这里手工补 /usr/bin/convert 等软链
    if tier in ("standard", "pro"):
        for tool in ["animate", "compare", "composite", "conjure", "convert",
                     "display", "identify", "import", "mogrify", "montage", "stream"]:
            real = "/usr/bin/" + tool + "-im6.q16"
            if real in new_paths:
                symlinks.setdefault("/usr/bin/" + tool, real)
        # libblas3 / liblapack3 的库放在 blas/ 与 lapack/ 子目录，顶层软链由 alternatives 创建
        alt_links = {
            "/usr/lib/aarch64-linux-gnu/libblas.so.3": "/usr/lib/aarch64-linux-gnu/blas/libblas.so.3",
            "/usr/lib/aarch64-linux-gnu/liblapack.so.3": "/usr/lib/aarch64-linux-gnu/lapack/liblapack.so.3",
        }
        for link, target in alt_links.items():
            if target in new_paths:
                symlinks.setdefault(link, target)

    if tier == "pro":
        log("[pro] pack android extras ...")
        for p, (data, mode) in gather_android_extras().items():
            extra_files[p] = (data, mode)
        # aapt2 / aapt 等软链到 /usr/local/bin
        for tool in ["aapt2", "aapt", "aidl", "zipalign", "adb", "fastboot"]:
            if ("/opt/android/sdk-tools/" + tool) in extra_files:
                symlinks["/usr/local/bin/" + tool] = "/opt/android/sdk-tools/" + tool
        # kotlinc 也要放进 /usr/local/bin：.bashrc 里的 PATH 追加只对交互式 shell 生效
        for tool in ["kotlinc", "kotlin"]:
            real = "/opt/android/kotlinc/bin/" + tool
            if real in extra_files:
                symlinks.setdefault("/usr/local/bin/" + tool, real)
        extra_files["/root/.gradle/gradle.properties"] = (
            b"android.aapt2FromMavenOverride=/opt/android/sdk-tools/aapt2\n", 0o644)
        added += ("\n# Android 开发环境\nexport JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64\n"
                  "export ANDROID_HOME=/opt/android\nexport ANDROID_SDK_ROOT=/opt/android\n"
                  "export PATH=$PATH:/opt/android/kotlinc/bin\n")
        # JDK 的 /usr/bin 软链
        jvm_bin = "/usr/lib/jvm/java-17-openjdk-arm64/bin/"
        for p in new_paths:
            if p.startswith(jvm_bin):
                tname = p[len(jvm_bin):]
                if "/" not in tname and tname not in ("jaotc",):
                    symlinks.setdefault("/usr/bin/" + tname, p)
        # gcc / g++ / binutils 的替代软链
        def pick(*names):
            for nm in names:
                if "/usr/bin/" + nm in new_paths:
                    return nm
            return None
        gcc_bin = pick("aarch64-linux-gnu-gcc-13", "gcc-13")
        gxx_bin = pick("aarch64-linux-gnu-g++-13", "g++-13")
        if gcc_bin:
            symlinks.setdefault("/usr/bin/gcc", "/usr/bin/" + gcc_bin)
            symlinks.setdefault("/usr/bin/aarch64-linux-gnu-gcc", "/usr/bin/" + gcc_bin)
        if gxx_bin:
            symlinks.setdefault("/usr/bin/g++", "/usr/bin/" + gxx_bin)
            symlinks.setdefault("/usr/bin/aarch64-linux-gnu-g++", "/usr/bin/" + gxx_bin)
        if gcc_bin:
            symlinks.setdefault("/usr/bin/cc", "/usr/bin/" + gcc_bin)
        if gxx_bin:
            symlinks.setdefault("/usr/bin/c++", "/usr/bin/" + gxx_bin)
        cpp_bin = pick("cpp-13", "aarch64-linux-gnu-cpp-13")
        if cpp_bin:
            symlinks.setdefault("/usr/bin/cpp", "/usr/bin/" + cpp_bin)
        for tool in ["ld", "ar", "as", "nm", "objdump", "objcopy", "strip", "ranlib", "readelf", "size", "strings"]:
            target = pick("aarch64-linux-gnu-" + tool, tool)
            if target and target != tool:
                # 指向带前缀的真实文件，避免自己指自己
                if ("/usr/bin/" + tool) not in new_paths:
                    symlinks.setdefault("/usr/bin/" + tool, "/usr/bin/" + target)
            elif target and target == tool:
                pass
        # 处理 binutils：若 /usr/bin/<tool> 是软链（在 deb 中已存在）则不覆盖

    if added:
        extra_files["/root/.bashrc"] = ((bashrc + added).encode("utf-8"), 0o644)

    if tier == "pro":
        # JDK 的 cacerts 是软链到 /etc/ssl/certs/java/cacerts，正常由 postinst 生成，
        # 离线解包不会跑 postinst，这里直接按 JKS 格式生成一份
        with tarfile.open(backup, "r:gz") as bt:
            pem = bt.extractfile("./etc/ssl/certs/ca-certificates.crt").read()
        jks, n_ca = make_jks_cacerts(pem)
        extra_files["/etc/ssl/certs/java/cacerts"] = (jks, 0o644)
        log(f"[pro] cacerts: {n_ca} 个 CA -> {len(jks)} bytes")

    # 计算跳过集合与附加目录
    skip = set(new_paths)
    for p in list(extra_files.keys()) + list(symlinks.keys()):
        skip.add(p)
    extra_dirs = set()
    for p in list(extra_files.keys()) + list(symlinks.keys()):
        d = p.rsplit("/", 1)[0]
        while d and d != "/":
            extra_dirs.add(d)
            d = d.rsplit("/", 1)[0]

    log(f"[{tier}] write {new_img} ...")
    written = 0
    count = 0
    t0 = time.time()
    existing = set()
    with open(new_img, "wb") as raw:
        gz = gzip.GzipFile(fileobj=raw, mode="wb", compresslevel=6, mtime=0)
        with tarfile.open(fileobj=gz, mode="w|", format=tarfile.GNU_FORMAT) as out:
            # 1) 原镜像（跳过被覆盖的路径）
            with tarfile.open(src_img, "r|gz") as src:
                for m in src:
                    p = canon(m.name)
                    existing.add(p)
                    if p in skip and p != "/":
                        continue
                    if m.isreg():
                        data = src.extractfile(m).read()
                        out.addfile(m, io.BytesIO(data))
                        written += len(data)
                    else:
                        out.addfile(m)
                    count += 1
                    if count % 5000 == 0:
                        log(f"  copy {count} entries, {time.time()-t0:.0f}s")

            # 2) 各 deb 的文件
            for idx, dp in enumerate(deb_paths, 1):
                tf = open_deb_data(dp)
                try:
                    for m in tf:
                        if m.isreg():
                            data = tf.extractfile(m).read()
                            m.size = len(data)
                            out.addfile(m, io.BytesIO(data))
                            written += len(data)
                        else:
                            out.addfile(m)
                        count += 1
                finally:
                    tf.close()
                if idx % 40 == 0 or idx == len(deb_paths):
                    log(f"  debs {idx}/{len(deb_paths)}, {time.time()-t0:.0f}s")

            # 3) 附加目录
            emitted = set()
            for d in sorted(extra_dirs):
                if d in emitted or d in existing or d in new_paths:
                    continue
                emitted.add(d)
                out.addfile(tar_info(d, "dir"))
            # 4) 附加文件与软链
            for p, (data, mode) in extra_files.items():
                ti = tar_info(p, "file", mode=mode, size=len(data))
                out.addfile(ti, io.BytesIO(data))
                count += 1
            for p, target in symlinks.items():
                if p in extra_files:
                    continue
                ti = tar_info(p, "sym", link=target)
                out.addfile(ti)
                count += 1
        gz.close()

    size_mb = os.path.getsize(new_img) / 1048576
    log(f"[{tier}] done entries={count} size={size_mb:.1f} MB time={time.time()-t0:.0f}s")

    # 校验关键路径
    have = set()
    with tarfile.open(new_img, "r:gz") as t:
        for m in t:
            have.add(canon(m.name))
    checks = ["/usr/bin/unzip", "/usr/bin/file", "/usr/bin/sqlite3", "/usr/bin/rg",
              "/usr/bin/rsync", "/usr/bin/lsof", "/usr/bin/killall"]
    if tier in ("standard", "pro"):
        checks += ["/usr/bin/ffmpeg", "/usr/bin/ffprobe", "/usr/bin/convert", "/usr/bin/mogrify"]
    if tier == "pro":
        checks += ["/usr/bin/gcc", "/usr/bin/g++", "/usr/bin/make", "/usr/bin/java",
                   "/usr/bin/javac", "/opt/android/platforms/android-35/android.jar",
                   "/opt/android/build-tools-lib/d8.jar", "/opt/android/build-tools-lib/apksigner.jar",
                   "/opt/android/kotlinc/bin/kotlinc", "/usr/local/bin/kotlinc",
                   "/usr/local/bin/aapt2",
                   "/usr/lib/jvm/java-17-openjdk-arm64/bin/java",
                   "/etc/ssl/certs/java/cacerts"]
    missing_chk = [c for c in checks if c not in have]
    log("check missing:", missing_chk if missing_chk else "none")
    if missing_chk:
        raise RuntimeError("verify failed: " + ", ".join(missing_chk))

    shutil.copy2(new_img, img)
    os.remove(new_img)
    log(f"[{tier}] installed -> {img}")


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return
    cmd = sys.argv[1]
    if cmd == "listzip":
        cmd_listzip(sys.argv[2])
        return
    tier = sys.argv[2]

    if cmd == "resolve":
        db = load_indexes()
        log("index packages:", len(db))
        sel, missing = Resolver(db).resolve(TIERS[tier])
        total = sum(p["size"] for p in sel.values())
        log(f"tier={tier} packages={len(sel)} download={total/1048576:.1f} MB")
        if missing:
            log("MISSING:", sorted(set(missing))[:20])
        for n in sorted(sel):
            p = sel[n]
            log(f"  {n:32s} {p['version']:24s} {p['size']/1024:8.0f} KB  {p['suite']}")
        return

    if cmd == "fetch":
        cmd_fetch(tier)
        return

    if cmd == "build":
        cmd_build(tier)
        return


if __name__ == "__main__":
    main()
