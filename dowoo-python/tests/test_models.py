"""모델 목록 조회와 필터링을 검증한다. 실제 API는 호출하지 않는다."""

import json
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

import httpx
import pytest

from app.translate import models, openai_client

REAL_ASYNC_CLIENT = httpx.AsyncClient


def _mock_httpx(handler):
    transport = httpx.MockTransport(handler)
    # models와 openai_client가 같은 httpx 모듈을 쓰므로 한 번만 바꾸면 된다.
    return patch.object(httpx, "AsyncClient", side_effect=lambda **kw: REAL_ASYNC_CLIENT(transport=transport, **kw))


async def test_openai_keeps_only_text_gpt_models_newest_first():
    ids = ["gpt-6-luna", "gpt-6.1-terra", "gpt-6-luna-2026-10-01", "gpt-image-2", "gpt-realtime", "text-embedding-3", "o3"]
    data = [{"id": model_id, "created": i} for i, model_id in enumerate(ids)]
    with _mock_httpx(lambda request: httpx.Response(200, json={"data": data})):
        found = await models.list_models("openai", ["sk-test"])
    assert [m["id"] for m in found] == ["gpt-6.1-terra", "gpt-6-luna"]


async def test_gemini_filters_and_falls_back_to_next_key():
    async def pages():
        for name, actions in [
            ("models/gemini-3.8-flash", ["generateContent"]),
            ("models/gemini-3.8-flash-image", ["generateContent"]),
            ("models/gemini-embedding-2", ["embedContent"]),
            ("models/gemma-4", ["generateContent"]),
        ]:
            yield SimpleNamespace(name=name, display_name=name.upper(), supported_actions=actions)

    with patch.object(models.genai, "Client") as client:
        client.return_value.aio.models.list = AsyncMock(side_effect=[RuntimeError("expired"), pages()])
        found = await models.list_models("gemini", ["dead", "alive"])
    assert found == [{"id": "gemini-3.8-flash", "name": "MODELS/GEMINI-3.8-FLASH"}]


async def test_last_error_is_raised_when_every_key_fails():
    with _mock_httpx(lambda request: httpx.Response(401, json={"error": {"message": "bad key"}})):
        with pytest.raises(openai_client.OpenAIError, match="bad key"):
            await models.list_models("openai", ["sk-test"])


async def test_openai_retries_when_model_rejects_reasoning_effort():
    efforts = []

    def handler(request):
        reasoning = json.loads(request.content).get("reasoning")
        efforts.append(reasoning and reasoning["effort"])
        if reasoning:
            return httpx.Response(400, json={"error": {"message": "unsupported", "param": "reasoning.effort"}})
        return httpx.Response(200, text='data: {"type": "response.output_text.delta", "delta": "번역"}\n\n')

    with _mock_httpx(handler):
        deltas = [d async for d in openai_client.stream_text("gpt-x", "sk-test", "규칙", "第一行")]
    assert efforts == ["none", "low", None]
    assert deltas == ["번역"]
