"""
provider="openai" 경로를 검증한다. 실제 OpenAI API는 호출하지 않고 httpx.MockTransport로
Responses API 스트림(SSE)을 흉내 낸다.
"""

import asyncio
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


async def _translate(text, title=""):
    return [item async for item in translate_stream(
        api_keys=["sk-test"], models=["gpt-6-luna"], system_prompt="규칙 {{memo}}", translation_note="용어",
        original_text=text, thinking_budget=None, provider="openai", title=title,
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


async def _translate_with_title(original, title, reply):
    requests = []

    def handler(request):
        requests.append(request)
        return httpx.Response(200, text=_sse({"type": "response.output_text.delta", "delta": reply}))

    with _mock_openai(handler):
        events = await _translate(original, title)
    titles = [e["data"]["text"] for e in events if e["event"] == "title"]
    lines = [e["data"]["text"] for e in events if e["event"] == "line"]
    return json.loads(requests[0].content)["input"], titles, lines, events[-1]["data"]["translatedText"]


async def test_title_is_sent_as_first_line_and_split_out():
    sent, titles, lines, done = await _translate_with_title("第一行\n第二行", "第一章 开始", "제1장 시작\n첫 줄\n둘째 줄")

    assert sent == "第一章 开始\n第一行\n第二行"
    assert titles == ["제1장 시작"]
    assert lines == ["첫 줄", "둘째 줄"]
    assert done == "첫 줄\n둘째 줄"


async def test_title_already_in_body_is_not_duplicated_and_stays_in_body():
    sent, titles, lines, done = await _translate_with_title("第一章 开始\n第一行", "第一章\u3000开始", "제1장 시작\n첫 줄")

    assert sent == "第一章 开始\n第一行"
    assert titles == ["제1장 시작"]
    assert lines == ["제1장 시작", "첫 줄"]
    assert done == "제1장 시작\n첫 줄"


async def test_openai_is_not_cut_by_first_text_timeout():
    # GPT는 넘길 키가 하나뿐이라 30초 제한 없이 Core API 유휴 타임아웃(5분)까지 기다린다.
    async def slow_handler(request):
        await asyncio.sleep(0.2)
        return httpx.Response(200, text=_sse({"type": "response.output_text.delta", "delta": "늦게 온 번역"}))

    with _mock_openai(slow_handler), patch("app.translate.gemini_client.FIRST_TEXT_TIMEOUT_SECONDS", 0.05):
        events = await _translate("第一行")

    assert events[-1] == {"event": "done", "data": {"translatedText": "늦게 온 번역"}}
