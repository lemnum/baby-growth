#!/usr/bin/env python3
"""本地联调：给某个手机号（或生成一个邀请码）发一条注册邀请。

为什么需要它：准入只由邀请控制。`registration_open` 的种子值是 `false`（生产语义），
而新手机号如果没有被邀请，`/api/auth/sms/send` 会稳定返回 `403/3003 这个手机号还没有被邀请`。
不知道这一点会以为登录链路写错了。

本脚本直接往 `registration_invite` 插一条邀请，等价于管理员在小程序「管理」页里点一次：
  - 手机号邀请：对方在登录页用这个号收短信就能进，不用输码；
  - 邀请码：脚本把码打印出来，在登录页「输入邀请码」那一屏用。

用法（在 baby-growth 根目录）：
    python server/scripts/dev-grant-invite.py --phone 13900001234
    python server/scripts/dev-grant-invite.py --code
    python server/scripts/dev-grant-invite.py --phone 13900001234 --ttl-hours 72 --max-uses 1
    python server/scripts/dev-grant-invite.py --phone 13900001234 --db ./data/x.db

> 不改成"打开 registration_open"：那等于任何微信点开小程序就有账号，
> 两种邀请都成了摆设——本地看着能跑，上线被真实准入规则打回来。
"""

import argparse
import os
import secrets
import sqlite3
import sys
import time

DEFAULT_DB = os.path.join("data", "baby-growth.db")

# 与 RegistrationInviteService.CODE_CHARSET 一致：去掉 0 O 1 I L 这些念出来会错的字符
CODE_CHARSET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
CODE_LENGTH = 8


def new_code() -> str:
    return "".join(secrets.choice(CODE_CHARSET) for _ in range(CODE_LENGTH))


def main() -> int:
    parser = argparse.ArgumentParser(description="发一条本地联调用的注册邀请")
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--phone", help="按手机号邀请（对方直接用这个号收短信进入）")
    group.add_argument("--code", action="store_true", help="生成一个 8 位邀请码并打印出来")
    parser.add_argument("--ttl-hours", type=int, default=24, help="有效期小时数（默认 24）")
    parser.add_argument("--max-uses", type=int, default=1, help="可用次数（默认 1）")
    parser.add_argument("--db", default=DEFAULT_DB, help=f"SQLite 文件路径（默认 {DEFAULT_DB}）")
    args = parser.parse_args()

    if not os.path.exists(args.db):
        print(f"找不到数据库：{args.db}", file=sys.stderr)
        print("先启动一次服务（Flyway 会在启动时建库）：", file=sys.stderr)
        print("  ./gradlew :server:bootstrap:bootRun", file=sys.stderr)
        return 1

    channel = "phone" if args.phone else "code"
    target = args.phone if args.phone else None
    if target is not None and not (len(target) == 11 and target.isdigit() and target[0] == "1"):
        print(f"手机号看着不对：{target}", file=sys.stderr)
        return 1

    now = int(time.time() * 1000)
    expire_at = now + max(1, args.ttl_hours) * 3_600_000
    code = new_code()

    # timeout：服务进程可能正持有写锁（SQLite 单写者），等 5 秒再放弃
    conn = sqlite3.connect(args.db, timeout=5)
    try:
        conn.execute(
            "INSERT INTO registration_invite"
            "(code, channel, target_value, max_uses, used_count, status, expire_at, "
            " created_by, created_at, deleted_seq) "
            "VALUES (?, ?, ?, ?, 0, 'pending', ?, 0, ?, 0)",
            (code, channel, target, max(1, args.max_uses), expire_at, now),
        )
        conn.commit()
    except sqlite3.OperationalError as ex:
        print(f"写不进去：{ex}", file=sys.stderr)
        print("库是不是还没迁移到 V4（registration_invite 表）？", file=sys.stderr)
        return 1
    finally:
        conn.close()

    hours = max(1, args.ttl_hours)
    if channel == "phone":
        print(f"已邀请手机号 {target}，{hours} 小时内有效，可用 {max(1, args.max_uses)} 次。")
        print("在登录页填这个号 → 获取验证码 → 后端日志里找 6 位码。")
    else:
        print(f"邀请码：{code}")
        print(f"{hours} 小时内有效，可用 {max(1, args.max_uses)} 次。在登录页「输入邀请码」那一屏用。")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
