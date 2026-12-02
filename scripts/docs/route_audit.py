#!/usr/bin/env python3
"""接口文档与实现的路由差集审计（只读）。

用法：
    python scripts/docs/route_audit.py            # 默认比对 docs/用户端后端接口文档.md
    python scripts/docs/route_audit.py --verbose  # 同时打印两侧路由总数

判定：
    - 从所有 ``*Controller.java`` 里解析「类级 @RequestMapping + 方法级 @GetMapping 等」，
      拼出 ``METHOD /path``；同文件里 ``static final String XXX = "/..."`` 的常量会被解析；
    - 从文档正文中抓取所有 ``METHOD /api/...`` 形式的片段（含代码块与行内代码）；
    - 两边都**忽略 /api/admin/**：管理端接口另有《管理端接口验证手册》，
      把它们算进来只会让这份文档被迫重复一份管理端清单；
    - 差集非空 → 退出码 1。

这个脚本刻意不生成文档：生成出来的表格永远和代码一致，也就永远发现不了
「有人改了路由忘了写文档」——而那正是它存在的理由。
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BACKEND = ROOT / "campus-bounty-user-backend" / "src" / "main" / "java"
DOC = ROOT / "docs" / "用户端后端接口文档.md"

VERBS = ("Get", "Post", "Put", "Patch", "Delete")
METHOD_ORDER = {"GET": 0, "POST": 1, "PUT": 2, "PATCH": 3, "DELETE": 4}

CLASS_MAPPING = re.compile(r'@RequestMapping\s*\(\s*(?:value\s*=\s*)?"([^"]*)"')
CONSTANT = re.compile(r'(?:static\s+final|final\s+static)\s+String\s+(\w+)\s*=\s*"([^"]*)"')
METHOD_MAPPING = re.compile(
    r'@(?P<verb>' + "|".join(VERBS) + r')Mapping\s*'
    r'(?:\(\s*(?:value\s*=\s*)?(?:"(?P<literal>[^"]*)"|(?P<constant>[A-Z_][A-Z0-9_]*))?[^)]*\))?'
)
DOC_ROUTE = re.compile(r'\b(GET|POST|PUT|PATCH|DELETE)\s+(/api/[A-Za-z0-9_\-{}/.]+)')
ADMIN_PREFIX = "/api/admin"


def join_paths(base: str, leaf: str) -> str:
    base = (base or "").strip()
    leaf = (leaf or "").strip()
    if not base:
        return leaf or "/"
    if not leaf:
        return base
    return base.rstrip("/") + "/" + leaf.lstrip("/")


def code_routes() -> set[tuple[str, str]]:
    routes: set[tuple[str, str]] = set()
    for path in BACKEND.rglob("*Controller.java"):
        text = path.read_text(encoding="utf-8")
        if "@RestController" not in text and "@Controller" not in text:
            continue
        constants = {name: value for name, value in CONSTANT.findall(text)}
        class_match = CLASS_MAPPING.search(text)
        base = class_match.group(1) if class_match else ""
        for match in METHOD_MAPPING.finditer(text):
            verb = match.group("verb").upper()
            literal = match.group("literal")
            constant = match.group("constant")
            if literal is not None:
                leaf = literal
            elif constant:
                leaf = constants.get(constant, "")
            else:
                leaf = ""
            full = join_paths(base, leaf)
            if full.startswith(ADMIN_PREFIX):
                continue
            # 文档侧只抓 ``/api/...`` 片段，实现侧也必须同一口径：
            # 否则 /uploads/{filename} 这类「不是 API、是文件出口」的路由
            # 永远无法在文档里被匹配到，差集恒非空——那不是漏了文档，是尺子不对。
            if not full.startswith("/api"):
                continue
            routes.add((verb, full))
    return routes


def doc_routes() -> set[tuple[str, str]]:
    text = DOC.read_text(encoding="utf-8")
    routes: set[tuple[str, str]] = set()
    for verb, path in DOC_ROUTE.findall(text):
        if path.startswith(ADMIN_PREFIX):
            continue
        routes.add((verb, path.rstrip(".,;，")))
    return routes


def show(routes: set[tuple[str, str]]) -> str:
    ordered = sorted(routes, key=lambda item: (item[1], METHOD_ORDER.get(item[0], 9)))
    return "\n".join(f"  {verb:<6} {path}" for verb, path in ordered)


def main() -> int:
    parser = argparse.ArgumentParser(description="比对控制器路由与接口文档")
    parser.add_argument("--verbose", action="store_true", help="打印两侧路由总数")
    args = parser.parse_args()

    if not DOC.exists():
        print(f"找不到接口文档：{DOC}", file=sys.stderr)
        return 2

    implemented = code_routes()
    documented = doc_routes()
    only_code = implemented - documented
    only_doc = documented - implemented

    if args.verbose:
        print(f"实现侧路由 {len(implemented)} 条，文档侧 {len(documented)} 条")

    if not only_code and not only_doc:
        print(f"OK：{len(implemented)} 条用户端路由与文档完全一致")
        return 0

    if only_code:
        print("文档缺少以下实现中的路由：")
        print(show(only_code))
    if only_doc:
        print("文档中存在但实现里没有的路由：")
        print(show(only_doc))
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
