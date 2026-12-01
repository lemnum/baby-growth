#!/usr/bin/env python3
"""本地联调开关：打开/关闭自助注册。

为什么需要它：`registration_open` 的种子值是 `false`（生产语义），
所以在本地用新手机号登录时，`/api/auth/sms/send` 会稳定返回 `403/3003 账号未开通`。
不知道这一点会以为登录链路写错了。

用法（在 baby-growth 根目录）：
    python server/scripts/dev-enable-registration.py                 # 打开
    python server/scripts/dev-enable-registration.py --off           # 关闭
    python server/scripts/dev-enable-registration.py --db ./data/x.db

配置是每次请求现读 `system_config`，改完不需要重启服务。
"""

import argparse
import os
import sqlite3
import sys

DEFAULT_DB = os.path.join("data", "baby-growth.db")
KEY = "registration_open"


def main() -> int:
    parser = argparse.ArgumentParser(description="切换本地联调的自助注册开关")
    parser.add_argument("--db", default=DEFAULT_DB, help=f"SQLite 文件路径（默认 {DEFAULT_DB}）")
    parser.add_argument("--off", action="store_true", help="关闭而不是打开")
    args = parser.parse_args()

    if not os.path.exists(args.db):
        print(f"找不到数据库：{args.db}", file=sys.stderr)
        print("先启动一次服务（Flyway 会在启动时建库）：", file=sys.stderr)
        print("  ./gradlew :server:bootstrap:bootRun", file=sys.stderr)
        return 1

    value = "false" if args.off else "true"
    # timeout：服务进程可能正持有写锁（SQLite 单写者），等 5 秒再放弃
    conn = sqlite3.connect(args.db, timeout=5)
    try:
        cur = conn.execute(
            "UPDATE system_config SET config_value = ?, updated_at = CAST(strftime('%s','now') AS INTEGER) * 1000 "
            "WHERE config_key = ?",
            (value, KEY),
        )
        if cur.rowcount == 0:
            print(f"没找到配置项 {KEY}，库是不是还没迁移？", file=sys.stderr)
            return 1
        conn.commit()
        row = conn.execute(
            "SELECT config_value FROM system_config WHERE config_key = ?", (KEY,)
        ).fetchone()
        print(f"{KEY} = {row[0]}")
        print("新手机号可以自助注册了。" if value == "true" else "已关闭自助注册，新手机号会得到 403/3003。")
    finally:
        conn.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
