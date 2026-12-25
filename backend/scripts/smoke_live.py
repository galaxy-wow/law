"""Send only the synthetic examples below. Local development service, no API keys in this file."""

import argparse
import json
import secrets
from uuid import uuid4

import httpx


def check(r, status):
    if r.status_code != status:
        raise RuntimeError(
            f"HTTP {r.status_code} on {r.request.url.path} (expected {status})"
        )
    return r.json() if r.content else None


def verify(client, allow_remote, single=False):
    status = check(client.get("/health"), 200)
    if not status.get("configured"):
        raise RuntimeError("未配置真实模型。账号与单元测试可独立运行。")
    if status.get("vendor")!="DeepSeek" or status.get("provider")!="remote" or status.get("model") not in ("deepseek-flash","deepseek-v4-pro"):
        raise RuntimeError("仅允许已配置的 DeepSeek 官方服务")
    if not allow_remote:
        raise RuntimeError(
            "检测到外部模型。只在有费用与发送授权时才加 --allow-remote。"
        )
    email, password = "smoke-" + uuid4().hex + "@example.com", secrets.token_urlsafe(24)
    check(
        client.post("/auth/register", json={"email": email, "password": password}), 201
    )

    def login():
        bearer = check(
            client.post("/auth/login", data={"username": email, "password": password}),
            200,
        )
        return {"Authorization": "Bearer " + bearer["access_token"]}

    headers = login()
    turns = []

    def send(task, question, excerpts=None):
        turns.append({"role": "user", "content": question})
        req = {
            "request_id": str(uuid4()),
            "approved": True,
            "task": task,
            "messages": turns,
            "excerpts": excerpts or [],
        }
        reply = check(client.post("/v1/chat", headers=headers, json=req), 200)
        if reply["request_id"] != req["request_id"] or reply["mode"] != "ai":
            raise RuntimeError("响应标识或类型错误。")
        if reply["citations"] or reply["legal_basis"] != "NO_VERIFIED_SOURCE":
            raise RuntimeError("咨询端点不应直接给出法条，请使用受控法源检索。")
        print(
            json.dumps(
                {
                    k: reply[k]
                    for k in ("model", "provider", "usage", "elapsed_ms", "answer")
                },
                ensure_ascii=False,
            )
        )
        turns.append({"role": "assistant", "content": reply["answer"]})
        return reply["answer"]

    try:
        check(client.get("/users/me", headers=headers), 200)
        check(
            client.post(
                "/users/me/name", json={"display_name": "联调"}, headers=headers
            ),
            200,
        )
        a = send(
            "consult",
            "我办了健身卡，卡里还剩17次。商家口头拒绝了退卡。请给我一句下一步建议。",
        )
        if single:
            if len(a)<8:
                raise RuntimeError("回答异常")
            return
        b = send(
            "draft",
            "沿用上轮我说的剩余次数。帮我向商家写一句话，写明卡里还剩几次，请对方发书面明细。",
        )
        turns.clear()
        c = send(
            "facts",
            "请仅提取材料中收到了什么，以及还要补什么，不推断退款。",
            [{"id": "M04", "text": "已收到截图，请再补一下完整的付款记录。"}],
        )
        if not (
            any(
                x in a
                for x in (
                    "商家",
                    "门店",
                    "合同",
                    "记录",
                    "协议",
                    "凭证",
                    "明细",
                    "客服",
                    "退卡",
                )
            )
            and ("17" in b or "十七" in b)
            and "截图" in c
            and "记录" in c
        ):
            raise RuntimeError(
                "已收到模型回复，但未通过最小内容检查，请复核模型与提示。"
            )
        print("通过初筛。还须人工检查角色、事实、语气及来源。")
    finally:
        check(client.post("/auth/logout", headers=headers), 204)
        check(client.get("/users/me", headers=headers), 401)
        check(
            client.request(
                "DELETE", "/users/me", headers=login(), json={"password": password}
            ),
            204,
        )
        print("退出后 401，已删除本次合成账号。")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", default=8000, type=int)
    parser.add_argument("--allow-remote", action="store_true")
    parser.add_argument("--single",action="store_true")
    args = parser.parse_args()
    with httpx.Client(
        base_url=f"http://127.0.0.1:{args.port}", timeout=95, trust_env=False
    ) as c:
        verify(c, args.allow_remote,args.single)
