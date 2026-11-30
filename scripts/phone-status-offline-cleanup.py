#!/usr/bin/env python3
"""离线的 phone-status 收尾：改写过的问候提示还原、删掉 phone-greet 任务。

WebUI 里卸载/禁用插件时，插件自己的 dispose 会做同样的清理；这个脚本只用于
「服务停着、直接在 chatluna.yml 里删掉节点」的离线场景，或者在清理逻辑被跳过
之后补一刀。

用法：
    python3 scripts/phone-status-offline-cleanup.py [--db PATH] [--force]

默认 db=/root/chatluna/data/chatluna.db；若 chatluna.service 正在运行则拒绝执行
（内存里的 job 缓存会把它再写回去），--force 可跳过该检查。
"""
import argparse
import json
import os
import sqlite3
import subprocess
import sys

# 与 external/phone-status/index.mjs 的 GREET_DIRECT / GREET_GROUP 保持一致。
DIRECT = (
    "先用 phone_status 取主人手机状态（昨夜睡眠/亮屏、今日步数、屏幕时间、电量），"
    "问候里引用真实数字；missing 里的字段不要编造。"
)
GROUP = (
    "先用 phone_status 取主人手机状态，但只引用作息类数字（睡眠、步数、电量），"
    "不要提应用使用明细、位置等私人细节；missing 里的字段不要编造。"
)


def service_active() -> bool:
    try:
        return subprocess.run(
            ["systemctl", "is-active", "--quiet", "chatluna.service"], check=False
        ).returncode == 0
    except FileNotFoundError:
        return False


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--db", default="/root/chatluna/data/chatluna.db")
    parser.add_argument("--force", action="store_true")
    args = parser.parse_args()

    if not os.path.exists(args.db):
        print(f"db not found: {args.db}", file=sys.stderr)
        return 1
    if service_active() and not args.force and args.db == "/root/chatluna/data/chatluna.db":
        print("chatluna.service is running; stop it first (or pass --force).", file=sys.stderr)
        return 1

    con = sqlite3.connect(args.db)
    removed = 0
    restored = 0
    try:
        rows = con.execute("select id, data from chatluna_schedule").fetchall()
        for row_id, data in rows:
            try:
                job = json.loads(data)
            except json.JSONDecodeError:
                continue
            key = str(job.get("key") or "")
            if key.startswith("phone-greet:"):
                con.execute("delete from chatluna_schedule where id = ?", (row_id,))
                removed += 1
                continue
            if not key.startswith("greet:"):
                continue
            action = job.get("action") or {}
            reason = action.get("reason")
            if not isinstance(reason, str):
                continue
            cleaned = reason.replace(f" {DIRECT}", "").replace(f" {GROUP}", "")
            if cleaned != reason:
                action["reason"] = cleaned
                job["action"] = action
                con.execute(
                    "update chatluna_schedule set data = ? where id = ?",
                    (json.dumps(job, ensure_ascii=False), row_id),
                )
                restored += 1
        con.commit()
    finally:
        con.close()

    print(f"removed phone-greet jobs: {removed}; restored greeting reasons: {restored}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
