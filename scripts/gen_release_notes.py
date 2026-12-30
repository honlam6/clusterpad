#!/usr/bin/env python3
"""Generate Chinese categorized release notes from git commits (feat/fix/perf/docs/...)."""
import re
import subprocess
import sys


def main():
    rng = sys.argv[1] if len(sys.argv) > 1 else "HEAD"
    tag = sys.argv[2] if len(sys.argv) > 2 else ""
    prev = sys.argv[3] if len(sys.argv) > 3 else ""
    tag = tag or "v6.4"
    notice = (
        "> [!WARNING]\n"
        "> **⚠️ 重要升级提示：请前往 GitHub 手动重新下载安装（必看）**\n"
        "> 此前旧版本（v3.8～v6.2）因 Android 9 系统签名校验接口兼容问题，会误报「新 APK 签名不一致」，"
        "导致**应用内自动更新无法覆盖安装**。请大家直接到 GitHub Release 页面手动下载 "
        f"`ClusterPad-{tag}-full.apk` 覆盖安装（与旧版签名完全一致，壁纸 / 车模 / 布局等数据不会丢失）：\n"
        f"> - GitHub 下载：https://github.com/honlam6/clusterpad/releases/tag/{tag}\n"
        f"> - Gitee 国内镜像：https://gitee.com/honlam6/clusterpad/releases/tag/{tag}\n"
        "> 装上本版后即可恢复车机内一键自动更新。\n"
    )
    try:
        log = subprocess.run(
            ["git", "log", "--pretty=format:%s", "--no-merges", rng],
            capture_output=True, text=True, check=False,
        ).stdout.splitlines()
    except Exception:
        log = []
    groups = [
        ("feat", "✨ 新功能"),
        ("fix", "🐛 修复"),
        ("perf", "⚡ 性能优化"),
        ("docs", "📚 文档"),
        ("refactor", "♻️ 重构"),
        ("chore", "🔧 维护"),
    ]
    buckets = {k: [] for k, _ in groups}
    other = []
    pat = re.compile(r"^(feat|fix|perf|docs|refactor|chore)(\([^)]*\))?!?:\s*(.*)$")
    for line in log:
        line = line.strip()
        if not line:
            continue
        m = pat.match(line)
        if m:
            buckets[m.group(1)].append(m.group(3))
        else:
            other.append(line)
    out = [notice, "", f"# ClusterPad {tag}".strip(), ""]
    out.append(f"变更范围：`{prev}..{tag}`" if prev else "首次发布 / 全量更新")
    out.append("")
    for k, title in groups:
        if buckets[k]:
            out.append(f"## {title}")
            out.extend(f"- {x}" for x in buckets[k])
            out.append("")
    if other:
        out.append("## 🔧 其他")
        out.extend(f"- {x}" for x in other)
        out.append("")
    if not log:
        out.append("- 本次发布包含 ClusterPad 最新构建产物与校验清单。")
    print("\n".join(out).strip())


if __name__ == "__main__":
    main()
