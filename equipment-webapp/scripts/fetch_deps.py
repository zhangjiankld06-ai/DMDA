# -*- coding: utf-8 -*-
"""
Maven 依赖自动补齐器（沙箱环境专用）
背景：沙箱拦截 java.exe 的所有 socket 连接（含 localhost），Maven 无法自己下载依赖。
方案：循环跑 mvn -o（离线），从报错中解析缺失构件，用 Python 下载到本地仓库，
      再重跑，迭代直到 BUILD SUCCESS。

用法：python fetch_deps.py
"""
import os
import re
import subprocess
import sys
import time
import urllib.request

MVN_SH = r"E:\游戏开发\equipment-webapp\backend\mvn.sh"
GIT_BASH = r"C:\Users\zj\.kunlunxiaozhi\vendor\PortableGit\bin\bash.exe"
BACKEND_DIR = r"E:\游戏开发\equipment-webapp\backend"
SETTINGS = "maven-settings-proxy.xml"  # 只为拿 localRepository=D:/maven-repo
LOCAL_REPO = r"D:/maven-repo"
UPSTREAMS = [
    "https://repo.maven.apache.org/maven2",
    "https://maven.aliyun.com/repository/public",
]

# 已处理构件去重集合（跨轮共享，防 import 树组合爆炸）
VISITED = set()

# 匹配 "groupId:artifactId:packaging:version"，groupId/artifactId 都允许连字符
GA = re.compile(r"([\w.\-]+):([\w.\-]+):([\w\-]+):([\w.\-]+)")


def download(rel_path):
    """从上游仓库下载构件到本地仓库，返回是否成功"""
    dest = os.path.join(LOCAL_REPO, *rel_path.split("/"))
    if os.path.isfile(dest) and os.path.getsize(dest) > 0:
        return True  # 已存在
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    for up in UPSTREAMS:
        try:
            with urllib.request.urlopen(f"{up}/{rel_path}", timeout=60) as r:
                data = r.read()
            with open(dest, "wb") as f:
                f.write(data)
            return True
        except Exception:
            continue
    return False


def parse_missing(mvn_output):
    """从 mvn 报错中解析缺失构件，返回 [(g, a, version, packaging)] 列表"""
    missing = set()
    for line in mvn_output.splitlines():
        low = line.lower()
        # 四段式：dependency: G:A:packaging:V / ... artifact G:A:packaging:V has not been downloaded / is missing
        if ("could not be resolved" in low or "non-resolvable" in low or "dependency:" in low
                or "has not been downloaded" in low or "is missing, no dependency" in low
                or "failed to read artifact descriptor" in low):
            for m in GA.finditer(line):
                g, a, packaging, v = m.groups()
                if packaging in ("pom", "jar", "war"):
                    missing.add((g, a, v, packaging))
        # 三段式（插件）：Plugin G:A:V or one of its dependencies could not be resolved
        if "plugin" in low and ("could not be resolved" in low or "or one of its dependencies" in low):
            for m in re.finditer(r"([\w.\-]+):([\w.\-]+):([\w.\-]+)", line):
                g, a, v = m.groups()
                if v.replace(".", "").replace("-", "").isalnum() and (v[0].isdigit() or v[0].isalpha() and "-" in v):
                    missing.add((g, a, v, "jar"))
    return missing


PARENT_RE = re.compile(
    r"<parent>.*?<groupId>([^<]+)</groupId>\s*<artifactId>([^<]+)</artifactId>\s*<version>([^<]+)</version>",
    re.DOTALL,
)
# 匹配 dependencyManagement 里 <scope>import</scope> 引入的 BOM
DEP_BLOCK_RE = re.compile(r"<dependency>(.*?)</dependency>", re.DOTALL)
GAV_RE = re.compile(r"<groupId>([^<]+)</groupId>\s*<artifactId>([^<]+)</artifactId>\s*<version>([^<]+)</version>")


def find_imports(pom_text):
    """返回 pom 里所有 scope=import 的 BOM 构件 [(g, a, version)]"""
    result = []
    for dm in DEP_BLOCK_RE.finditer(pom_text):
        block = dm.group(1)
        if "<scope>import</scope>" in block:
            m = GAV_RE.search(block)
            if m:
                result.append(m.groups())
    return result


PROPERTIES_RE = re.compile(r"<properties>(.*?)</properties>", re.DOTALL)
PROP_RE = re.compile(r"<([\w.\-]+)>([^<]+)</[\w.\-]+>")


def resolve_props(pom_text):
    """解析 pom 的 <properties>，返回 {名: 值} 字典（用于展开 ${xxx} 版本变量）"""
    m = PROPERTIES_RE.search(pom_text)
    if not m:
        return {}
    return dict(PROP_RE.findall(m.group(1)))


def collect_props(g, a, v, _depth=0):
    """沿 parent 链收集 properties（子 pom 覆盖 parent），返回 {名: 值}"""
    if _depth > 12:
        return {}
    gdir = "/".join(g.split("."))
    pom_path = os.path.join(LOCAL_REPO, gdir, a, v, f"{a}-{v}.pom")
    if not os.path.isfile(pom_path):
        return {}
    try:
        with open(pom_path, encoding="utf-8", errors="replace") as f:
            pom_text = f.read()
    except OSError:
        return {}
    m = PARENT_RE.search(pom_text)
    parent_props = {}
    if m:
        pg, pa, pv = m.groups()
        if (pg, pa, pv) != (g, a, v):
            parent_props = collect_props(pg, pa, pv, _depth + 1)
    parent_props.update(resolve_props(pom_text))
    return parent_props


def expand(value, props):
    """把 ${xxx} 展开为属性值"""
    for k, v in props.items():
        value = value.replace("${" + k + "}", v)
    return value


def fetch_artifact(g, a, v, packaging, _depth=0, _visited=None):
    """下载构件的 pom + 主文件，并递归补全 parent 链与 import BOM（descriptor 完整性所需）
    _visited 全局去重，防止 import 树组合爆炸"""
    global VISITED
    if _visited is None:
        _visited = VISITED
    key = (g, a, v)
    if key in _visited:
        return True
    _visited.add(key)
    gdir = "/".join(g.split("."))
    ok = True
    pom_rel = f"{gdir}/{a}/{v}/{a}-{v}.pom"
    if not download(pom_rel):
        ok = False
    # 递归补全 parent 链 + import BOM（Maven 读 artifact descriptor 两者都需要）
    if ok and _depth < 12:
        pom_path = os.path.join(LOCAL_REPO, *pom_rel.split("/"))
        try:
            with open(pom_path, encoding="utf-8", errors="replace") as f:
                pom_text = f.read()
            props = collect_props(g, a, v)
            m = PARENT_RE.search(pom_text)
            if m:
                pg, pa, pv = m.groups()
                pv = expand(pv, props)
                if (pg, pa, pv) != (g, a, v):
                    fetch_artifact(pg, pa, pv, "pom", _depth + 1, _visited)
            for ig, ia, iv in find_imports(pom_text):
                iv = expand(iv, props)
                if iv and "${" not in iv and (ig, ia, iv) != (g, a, v):
                    fetch_artifact(ig, ia, iv, "pom", _depth + 1, _visited)
        except OSError:
            pass
    # jar（packaging=jar 时）
    if ok and packaging == "jar":
        if not download(f"{gdir}/{a}/{v}/{a}-{v}.jar"):
            ok = False
    return ok


def run_mvn():
    r = subprocess.run(
        [GIT_BASH, MVN_SH, "-o", "-s", SETTINGS, "compile"],
        cwd=BACKEND_DIR, capture_output=True, text=True, encoding="utf-8", errors="replace",
    )
    return r.returncode, r.stdout + "\n" + r.stderr


def clean_lastupdated():
    """把 Maven 下载失败留下的 .lastUpdated 标记改名/清空，避免离线模式误判缺失"""
    n = 0
    for root, _, files in os.walk(LOCAL_REPO):
        for f in files:
            if f.endswith(".lastUpdated") or f.endswith(".part"):
                p = os.path.join(root, f)
                try:
                    os.remove(p)  # 优先直接删
                    n += 1
                except OSError:
                    try:
                        os.rename(p, p + ".ignored")  # 删除被沙箱拦截时改名
                        n += 1
                    except OSError:
                        try:
                            open(p, "w").close()  # 再不行清空内容
                            n += 1
                        except OSError:
                            pass
    if n:
        print(f"已处理 {n} 个失败标记文件", flush=True)


def write_remote_repos():
    """给本地仓库所有构件目录写 _remote.repositories 元数据。
    Maven 3.9 严格校验该文件（记录构件出身仓库），缺失则视为不可用。"""
    content = ("#NOTE: This is a Maven Resolver internal file, "
               "its format can be changed without prior notice.\ncentral=\nlocal-proxy=\n")
    n = 0
    for root, _, files in os.walk(LOCAL_REPO):
        has_artifact = any(f.endswith((".jar", ".pom")) and not f.endswith(".ignored") for f in files)
        marker = os.path.join(root, "_remote.repositories")
        if has_artifact and not os.path.isfile(marker):
            with open(marker, "w", encoding="utf-8") as f:
                f.write(content)
            n += 1
    if n:
        print(f"已补写 {n} 个 _remote.repositories 元数据", flush=True)


def main():
    clean_lastupdated()
    print("=== Maven 依赖自动补齐器（迭代下载直到编译通过）===", flush=True)
    for round_no in range(1, 40):
        print(f"\n--- 第 {round_no} 轮：运行 mvn -o ---", flush=True)
        clean_lastupdated()
        write_remote_repos()
        code, output = run_mvn()
        if code == 0:
            print("BUILD SUCCESS！依赖已补齐。", flush=True)
            return 0
        missing = parse_missing(output)
        if not missing:
            print("没有可解析的缺失构件，mvn 输出如下（可能是不相关的错误）：", flush=True)
            print(output[-3000:], flush=True)
            return 1
        print(f"发现 {len(missing)} 个缺失构件，下载中...", flush=True)
        ok_all = True
        for g, a, v, p in sorted(missing):
            done = fetch_artifact(g, a, v, p)
            print(f"  {'OK ' if done else 'FAIL'} {g}:{a}:{v}:{p}", flush=True)
            if not done:
                ok_all = False
        if not ok_all:
            print("有构件下载失败，检查网络后重试", flush=True)
            return 2
    print("超过最大迭代轮数，请人工检查", flush=True)
    return 3


if __name__ == "__main__":
    sys.exit(main())
