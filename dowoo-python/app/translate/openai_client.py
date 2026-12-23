import json
from typing import AsyncIterator

import httpx

RESPONSES_URL = "https://api.openai.com/v1/responses"
# 첫 토큰이 늦게 올 수 있어 read는 Core API 유휴 타임아웃(300초)에 맞춘다.
TIMEOUT = httpx.Timeout(300.0, connect=10.0)


class OpenAIError(Exception):
    """gemini_client._get_status가 status_code 속성으로 상태 코드를 읽는다."""

    def __init__(self, status_code: int, message: str):
        super().__init__(message)
        self.status_code = status_code


def error_message(raw: bytes) -> str:
    try:
        return json.loads(raw)["error"]["message"]
    except (ValueError, KeyError, TypeError):
        return raw.decode(errors="replace")[:300]


async def stream_text(model: str, api_key: str, instructions: str, text: str) -> AsyncIterator[str]:
    """Responses API 스트림에서 번역문 조각만 꺼내 보낸다. 번역에는 추론이 필요 없어 effort를 none으로
    보낸다 - 생략하면 기본값(medium)으로 돌아 첫 줄이 늦고 추론 토큰이 출력 단가로 과금된다.
    none을 거부(400)하는 모델은 low로, 추론 설정 자체가 없는 모델은 생략하고 다시 보낸다."""
    body = {
        "model": model,
        "instructions": instructions,
        "input": text,
        "store": False,
        "stream": True,
    }
    headers = {"Authorization": f"Bearer {api_key}"}
    async with httpx.AsyncClient(timeout=TIMEOUT) as client:
        for effort in ("none", "low", None):
            request_body = {**body, "reasoning": {"effort": effort}} if effort else body
            async with client.stream("POST", RESPONSES_URL, json=request_body, headers=headers) as response:
                if response.status_code != 200:
                    raw = await response.aread()
                    if response.status_code == 400 and effort and b"reasoning" in raw:
                        continue
                    raise OpenAIError(response.status_code, error_message(raw))
                async for line in response.aiter_lines():
                    if not line.startswith("data:"):
                        continue
                    event = json.loads(line[5:])
                    kind = event.get("type")
                    if kind == "response.output_text.delta":
                        yield event["delta"]
                    elif kind == "error":
                        raise OpenAIError(502, event.get("message") or "OpenAI 스트림 오류")
                    elif kind == "response.failed":
                        error = (event.get("response") or {}).get("error") or {}
                        raise OpenAIError(502, error.get("message") or "OpenAI 응답 실패")
                return
