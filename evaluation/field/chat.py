"""Host-only. Same primary endpoint and secret mount as the pilot. Synthetic text only."""

import json
import subprocess
import time
from pathlib import Path
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener


class DenyRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


class Chat:
    def __init__(self):
        info = json.loads(
            subprocess.check_output(["docker", "inspect", "rerag-demo-app-1"])
        )[0]
        env = dict(line.split("=", 1) for line in info["Config"]["Env"])
        self.model = env["RERAG_LLM_CHAT_MODEL"]
        base = env["RERAG_CHAT_BASE_URL"].rstrip("/")
        if base != "https://api.deepseek.com/v1":
            raise ValueError("Unapproved endpoint")
        self.url = base + "/chat/completions"
        secret = next(
            m["Source"]
            for m in info["Mounts"]
            if m["Destination"] == "/run/secrets/lab.chat.key"
        )
        self._token = Path(secret).read_text().strip()
        self.client = build_opener(ProxyHandler({}), DenyRedirect())

    def ask(self, prompt):
        data = {
            "model": self.model,
            "messages": [{"role": "user", "content": prompt}],
            "temperature": 0,
            "thinking": {"type": "disabled"},
            "max_tokens": 450,
        }
        req = Request(
            self.url,
            json.dumps(data).encode(),
            headers={
                "Content-Type": "application/json",
                "Authorization": "Bearer " + self._token,
            },
        )
        start = time.perf_counter()
        with self.client.open(req, timeout=35) as f:
            payload = json.load(f)
        return {
            "model": payload["model"],
            "text": payload["choices"][0]["message"]["content"],
            "usage": payload["usage"],
            "ms": round((time.perf_counter() - start) * 1000, 2),
        }


def backgrounds(corpus):
    chat = Chat()
    for doc in json.loads(Path(corpus + ".json").read_text())["docs"]:
        reply = chat.ask(
            "仅根据下面这一页合成手册，为每段写一句不超过25字的检索背景，保留标题中的对象和适用条件，不增加新事实。仅输出JSON字符串数组，按原顺序三项。"
            + json.dumps(doc, ensure_ascii=False)
        )
        print(json.dumps(dict(id=doc["id"], **reply), ensure_ascii=False), flush=True)


if __name__ == "__main__":
    import sys

    backgrounds(sys.argv[1])
