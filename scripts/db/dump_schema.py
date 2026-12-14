#!/usr/bin/env python3
"""从 db/migration/V*.sql 实跑出当前库结构，导出 docs/db/schema.sql；--check 只校验不改文件。

用法（在仓库根目录）：
    python scripts/db/dump_schema.py           # 重新生成 docs/db/schema.sql
    python scripts/db/dump_schema.py --check   # 只校验：迁移可执行、结构未漂移、约束行为生效

为什么这么做：文档里的 DDL 会过期，迁移文件不会。schema.sql 永远是"代码此刻会建出来的库"。
"""
import glob
import os
import re
import sqlite3
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
MIGRATION_DIR = os.path.join(
    ROOT, "server", "infrastructure", "src", "main", "resources", "db", "migration")
OUT = os.path.join(ROOT, "docs", "db", "schema.md")

HEADER = """# 当前库结构（自动生成，勿手改）

> 本文件由 `scripts/db/dump_schema.py` 从 `db/migration/V*.sql` 实跑导出，请勿手改。
> 只读快照，**不是可执行迁移**；建库一律走 Flyway（`spring.flyway.locations=classpath:db/migration`）。
> 不含任何种子数据：权限点/角色授权/配置见 V2、V3、V15、V17，疫苗目录见 V16、V20。
> 对应版本：{last}（{date} 实测：{tables} 表 / {indexes} 索引）
>
> 之所以是 `.md` 而不是 `.sql`：`scripts/git-hooks/layout.tsv` 规定 `.sql` 只能出现在
> `db/migration/`（唯一合法建表位置），本文件是快照不是迁移，故以代码块承载。
> 校验：`python scripts/db/dump_schema.py --check`

```sql
"""


def migration_files():
    files = glob.glob(os.path.join(MIGRATION_DIR, "V*.sql"))
    files.sort(key=lambda p: int(re.search(r"V(\d+)__", os.path.basename(p)).group(1)))
    return files


def build():
    """按版本序执行全部迁移，返回 (conn, 版本列表)。"""
    files = migration_files()
    if not files:
        sys.exit(f"没有找到迁移文件：{MIGRATION_DIR}")
    conn = sqlite3.connect(":memory:")
    conn.isolation_level = None
    conn.execute("PRAGMA foreign_keys = OFF")
    for f in files:
        try:
            conn.executescript(open(f, encoding="utf-8").read())
        except sqlite3.Error as e:
            sys.exit(f"[FAIL] {os.path.basename(f)}: {e}")
    versions = [os.path.basename(f).split("__")[0] for f in files]
    return conn, versions


def dump(conn, versions):
    tables = [r[0] for r in conn.execute(
        "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' "
        "ORDER BY name")]
    indexes = [r[0] for r in conn.execute(
        "SELECT name FROM sqlite_master WHERE type='index' AND name NOT LIKE 'sqlite_%' "
        "ORDER BY name")]

    out = []
    for t in tables:
        sql = conn.execute(
            "SELECT sql FROM sqlite_master WHERE type='table' AND name=?", (t,)).fetchone()[0]
        out.append(f"\n-- {t}\n{sql};\n")
    for i in indexes:
        sql = conn.execute(
            "SELECT sql FROM sqlite_master WHERE type='index' AND name=?", (i,)).fetchone()[0]
        if sql:                                  # 自动索引 sql 为 NULL，跳过
            out.append(f"{sql};\n")
    return "".join(out), len(tables), len(indexes)


def check_behaviour(conn):
    """迁移之外再验一遍：这些约束是"靠库兜住"的，退化了必须报警。"""
    problems = []
    now = 1764547200000

    def must_fail(label, sql, args=()):
        try:
            conn.execute(sql, args)
        except sqlite3.IntegrityError:
            return
        problems.append(f"{label} 未被拦截")

    def must_ok(label, sql, args=()):
        try:
            conn.execute(sql, args)
        except sqlite3.Error as e:
            problems.append(f"{label} 应成功却失败：{e}")

    must_ok("建用户",
            "INSERT INTO sys_user (username,status,register_source,registered_at) "
            "VALUES ('u1','active','self',?)", (now,))
    uid = conn.execute("SELECT id FROM sys_user WHERE username='u1'").fetchone()[0]
    must_fail("identity.identifier 为空",
              "INSERT INTO sys_user_identity (user_id,provider,identifier,created_at) "
              "VALUES (?,'wechat_union','',?)", (uid, now))
    must_ok("首个可登录手机号",
            "INSERT INTO sys_user_identity (user_id,provider,identifier,allow_login,created_at) "
            "VALUES (?,'phone','13800000001',1,?)", (uid, now))
    must_fail("同一用户第二条可登录手机号",
              "INSERT INTO sys_user_identity (user_id,provider,identifier,allow_login,created_at) "
              "VALUES (?,'phone','13800000002',1,?)", (uid, now))
    conn.execute("UPDATE sys_user_identity SET allow_login=0 WHERE identifier='13800000001'")
    must_ok("换绑：旧号停用后加新号",
            "INSERT INTO sys_user_identity (user_id,provider,identifier,allow_login,created_at) "
            "VALUES (?,'phone','13800000002',1,?)", (uid, now))

    must_ok("建用户 u2",
            "INSERT INTO sys_user (username,status,register_source,registered_at) "
            "VALUES ('u2','active','self',?)", (now,))
    u2 = conn.execute("SELECT id FROM sys_user WHERE username='u2'").fetchone()[0]
    conn.execute("UPDATE sys_user SET deleted_seq=id WHERE id=?", (u2,))
    must_ok("用户名逻辑删除后可复用",
            "INSERT INTO sys_user (username,status,register_source,registered_at) "
            "VALUES ('u2','active','self',?)", (now,))

    must_ok("建家庭",
            "INSERT INTO family (name,owner_member_id,created_at) VALUES ('F',0,?)", (now,))
    fid = conn.execute("SELECT id FROM family WHERE name='F'").fetchone()[0]
    conn.execute("INSERT INTO family_member (family_id,user_id,role,joined_at) "
                 "VALUES (?,?,'parent',?)", (fid, uid, now))
    must_ok("同家庭同号码首条 pending 邀请",
            "INSERT INTO family_invite (family_id,invitee_type,invitee_value,preset_role,"
            "expire_at,created_by,created_at) VALUES (?,'phone','13900000001','parent',?,?,?)",
            (fid, now + 86400000, uid, now))
    must_fail("同家庭第二条 pending 邀请（同号码）",
              "INSERT INTO family_invite (family_id,invitee_type,invitee_value,preset_role,"
              "expire_at,created_by,created_at) VALUES (?,'phone','13900000001','parent',?,?,?)",
              (fid, now + 86400000, uid, now))

    return problems


def main():
    check = "--check" in sys.argv
    conn, versions = build()
    body, ntab, nidx = dump(conn, versions)

    if check:
        if not os.path.exists(OUT):
            sys.exit(f"[FAIL] 缺少 {OUT}，先不带 --check 跑一次生成")
        current = open(OUT, encoding="utf-8").read()
        m = re.search(r"```sql\n(.*?)\n```", current, re.S)
        if not m:
            sys.exit("[FAIL] schema.md 里找不到 ```sql 代码块")
        # 只有"对应版本"那行带日期，比对时归一，其余逐字节比
        norm = lambda s: re.sub(r"^> 对应版本.*$", "> 对应版本: X", s, flags=re.M).strip()
        if norm(m.group(1)) != norm(body):
            sys.exit("[FAIL] schema.md 与迁移不一致（或有人手改过），重跑本脚本生成")
        problems = check_behaviour(conn)
        print(f"[OK] {versions[0]}–{versions[-1]} 迁移全部可执行：{ntab} 表 / {nidx} 索引")
        if problems:
            for p in problems:
                print("  [!!]", p)
            sys.exit(1)
        print("[OK] 约束行为断言全部通过")
        return

    import datetime
    head = HEADER.format(last=f"{versions[0]} … {versions[-1]}",
                         date=datetime.date.today().isoformat(),
                         tables=ntab, indexes=nidx)
    with open(OUT, "w", encoding="utf-8", newline="\n") as f:
        f.write(head + body.rstrip("\n") + "\n```\n")
    print(f"已写出 {os.path.relpath(OUT, ROOT)}：{ntab} 表 / {nidx} 索引（{versions[0]}–{versions[-1]}）")


if __name__ == "__main__":
    main()
