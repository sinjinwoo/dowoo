"""ixdzs8.com이 본문 대신 내려주는 봇 확인 페이지(응답 헤더 x-challenge)의 스크립트를 실행해 쿠키를 얻는다.

사이트가 쿠키 계산식을 수시로 바꿔서(2026-12-17 하루에 두 번) 식을 해석하지 않고 스크립트를 그대로 실행한다.
남이 준 코드라 파일/네트워크에 접근할 수단이 없는 V8에서 돌리고, V8은 무한 재귀 같은 스크립트나 동시 초기화에
프로세스째 죽을 수 있어서(직접 확인) 서버 안이 아니라 이 파일을 별도 프로세스로 띄워 실행한다.
"""

import re
import subprocess
import sys
from typing import Optional

TIMEOUT_SEC = 5
INLINE_SCRIPT_RE = re.compile(r"<script[^>]*>(.*?)</script>", re.S | re.I)
BROWSER_STUB = """
var window = globalThis, navigator = {webdriver: false}, location = {reload() {}},
    document = {cookie: "", body: {}}, setTimeout = (f) => f();
"""


def solve_challenge_cookie(html: str) -> Optional[tuple[str, str]]:
    """스크립트가 심으려던 쿠키의 (이름, 값). 얻지 못하면 None."""
    try:
        result = subprocess.run(
            [sys.executable, "-I", __file__],
            input="\n".join(INLINE_SCRIPT_RE.findall(html)),
            capture_output=True,
            encoding="utf-8",
            timeout=TIMEOUT_SEC,
        )
    except subprocess.TimeoutExpired:
        return None
    name, _, value = result.stdout.strip().split(";")[0].partition("=")
    return (name, value) if value else None


if __name__ == "__main__":
    from py_mini_racer import JSEvalException, MiniRacer

    ctx = MiniRacer()
    ctx.eval(BROWSER_STUB)
    try:
        ctx.eval(sys.stdin.read(), max_memory=64_000_000)
    except JSEvalException:
        pass  # 쿠키를 심은 뒤에 나는 오류는 상관없다.
    print(ctx.eval("document.cookie"))
