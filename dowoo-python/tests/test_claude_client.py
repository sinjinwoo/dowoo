"""
provider="claude" 경로를 검증한다. 실제 Anthropic API는 호출하지 않고 httpx2.MockTransport로
Messages API 스트림(SSE)을 흉내 낸다.
"""

import json
from unittest.mock import patch

import anthropic
import httpx2
import pytest

from app.translate import claude_client
from app.translate.gemini_client import translate_stream

REAL_ASYNC_ANTHROPIC = anthropic.AsyncAnthropic


def _sse(text, stop_reason="end_turn", stop_details=None):
    events = [
        ("message_start", {"type": "message_start", "message": {
            "id": "msg_1", "type": "message", "role": "assistant", "model": "claude-sonnet-5-5", "content": [],
            "stop_reason": None, "stop_sequence": None, "usage": {"input_tokens": 10, "output_tokens": 0}}}),
        ("content_block_start", {"type": "content_block_start", "index": 0,
                                 "content_block": {"type": "text", "text": ""}}),
        ("content_block_delta", {"type": "content_block_delta", "index": 0,
                                 "delta": {"type": "text_delta", "text": text}}),
        ("content_block_stop", {"type": "content_block_stop", "index": 0}),
        ("message_delta", {"type": "message_delta",
                           "delta": {"stop_reason": stop_reason, "stop_sequence": None, "stop_details": stop_details},
                           "usage": {"output_tokens": 5}}),
        ("message_stop", {"type": "message_stop"}),
    ]
    return "".join(f"event: {name}\ndata: {json.dumps(data, ensure_ascii=False)}\n\n" for name, data in events)


async def _translate(model, reply):
    requests = []

    def handler(request):
        requests.append(request)
        return httpx2.Response(200, text=reply, headers={"content-type": "text/event-stream"})

    transport = httpx2.MockTransport(handler)
    with patch(
        "app.translate.claude_client.anthropic.AsyncAnthropic",
        side_effect=lambda **kw: REAL_ASYNC_ANTHROPIC(http_client=httpx2.AsyncClient(transport=transport), **kw),
    ), patch("app.translate.gemini_client.genai.Client") as gemini_client:
        events = [item async for item in translate_stream(
            api_keys=["sk-ant-test"], models=[model], system_prompt="규칙 {{memo}}", translation_note="용어",
            original_text="第一行\n第二行", thinking_budget=None, provider="claude",
        )]
    gemini_client.assert_not_called()
    return requests, events


async def test_sonnet_streams_lines_with_thinking_off_and_refusal_fallback():
    requests, events = await _translate("claude-sonnet-5-5", _sse("첫 번째 줄입니다\n두 번째 줄입니다"))

    body = json.loads(requests[0].content)
    assert requests[0].headers["authorization"] == "Bearer sk-ant-test"
    assert "server-side-fallback-2026-07-01" in requests[0].headers["anthropic-beta"]
    assert body["system"] == "규칙 용어"
    assert body["thinking"] == {"type": "between_tools"}
    assert body["fallbacks"] == "default"
    assert [e["data"]["text"] for e in events if e["event"] == "line"] == ["첫 번째 줄입니다", "두 번째 줄입니다"]
    assert events[-1] == {"event": "done", "data": {"translatedText": "첫 번째 줄입니다\n두 번째 줄입니다"}}


async def test_sonnet_5_6_uses_low_effort_because_thinking_cannot_be_disabled():
    requests, _ = await _translate("claude-sonnet-5-6", _sse("번역"))

    body = json.loads(requests[0].content)
    assert "thinking" not in body
    assert body["output_config"] == {"effort": "low"}
    assert body["fallbacks"] == "default"


async def test_haiku_disables_thinking_without_fallback():
    requests, _ = await _translate("claude-haiku-5-5", _sse("번역"))

    body = json.loads(requests[0].content)
    assert body["thinking"] == {"type": "disabled"}
    assert "fallbacks" not in body


async def test_refusal_is_reported_as_error():
    stop_details = {"type": "refusal", "category": "general_harms", "explanation": None}
    _, events = await _translate("claude-sonnet-5-5", _sse("", stop_reason="refusal", stop_details=stop_details))

    assert events[-1]["event"] == "error"
    assert "general_harms" in events[-1]["data"]["message"]


async def _list_models(status, body):
    transport = httpx2.MockTransport(lambda request: httpx2.Response(status, json=body))
    with patch(
        "app.translate.claude_client.anthropic.AsyncAnthropic",
        side_effect=lambda **kw: REAL_ASYNC_ANTHROPIC(http_client=httpx2.AsyncClient(transport=transport), **kw),
    ):
        return await claude_client.list_models("sk-ant-test")


async def test_list_models_returns_id_and_name():
    model = {"type": "model", "id": "claude-sonnet-5-6", "display_name": "Claude Sonnet 5.6",
             "created_at": "2026-12-01T00:00:00Z"}
    body = {"data": [model], "has_more": False, "first_id": model["id"], "last_id": model["id"]}
    assert await _list_models(200, body) == [{"id": "claude-sonnet-5-6", "name": "Claude Sonnet 5.6"}]


async def test_list_models_reports_invalid_key():
    body = {"type": "error", "error": {"type": "authentication_error", "message": "invalid x-api-key"}}
    with pytest.raises(claude_client.ClaudeError) as caught:
        await _list_models(401, body)
    assert caught.value.status_code == 401
