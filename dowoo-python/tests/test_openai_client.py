"""
provider="openai" 경로를 검증한다. 실제 OpenAI API는 호출하지 않고 httpx.MockTransport로
Responses API 스트림(SSE)을 흉내 낸다.
"""

import json
from unittest.mock import patch

import httpx

from app.translate.gemini_client import translate_stream

REAL_ASYNC_CLIENT = httpx.AsyncClient


def _sse(*events):
    return "".join(f"event: {e['type']}\ndata: {json.dumps(e, ensure_ascii=False)}\n\n" for e in events)


def _mock_openai(handler):
    transport = httpx.MockTransport(handler)
    return patch(
        "app.translate.openai_client.httpx.AsyncClient",
        side_effect=lambda **kwargs: REAL_ASYNC_CLIENT(transport=transport, **kwargs),
    )


async def _translate(text):
    return [item async for item in translate_stream(
        api_keys=["sk-test"], models=["gpt-6-luna"], system_prompt="규칙 {{memo}}", translation_note="용어",
        original_text=text, thinking_budget=None, provider="openai",
    )]


async def test_openai_stream_translates_line_by_line():
    requests = []

    def handler(request):
        requests.append(request)
        return httpx.Response(200, text=_sse(
            {"type": "response.created"},
            {"type": "response.output_text.delta", "delta": "첫 번째 줄입니다\n두 번"},
            {"type": "response.output_text.delta", "delta": "째 줄입니다"},
            {"type": "response.completed"},
        ))

    with _mock_openai(handler), patch("app.translate.gemini_client.genai.Client") as gemini_client:
        events = await _translate("第一行\n第二行")

    gemini_client.assert_not_called()
    body = json.loads(requests[0].content)
    assert requests[0].headers["Authorization"] == "Bearer sk-test"
    assert body["instructions"] == "규칙 용어"
    assert body["reasoning"] == {"effort": "none"}
    assert [e["data"]["text"] for e in events if e["event"] == "line"] == ["첫 번째 줄입니다", "두 번째 줄입니다"]
    assert events[-1] == {"event": "done", "data": {"translatedText": "첫 번째 줄입니다\n두 번째 줄입니다"}}


async def test_openai_error_message_is_passed_through():
    def handler(request):
        return httpx.Response(429, json={"error": {"message": "You exceeded your current quota"}})

    with _mock_openai(handler):
        events = await _translate("第一行")

    assert events[-1] == {"event": "error", "data": {
        "code": "QUOTA_EXCEEDED", "message": "OpenAI 오류(429): You exceeded your current quota"}}
