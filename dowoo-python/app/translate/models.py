"""프로바이더별 모델 목록 조회 - 번역에 쓸 수 있는 텍스트 모델만 추린다."""

import re

import httpx
from google import genai

from app.translate import claude_client
from app.translate.openai_client import OpenAIError, error_message

OPENAI_MODELS_URL = "https://api.openai.com/v1/models"
TIMEOUT_SECONDS = 15
# ponytail: 목록 API가 용도를 알려주지 않아 이름으로 거른다 - 새 용도의 모델이 섞여 나오면 여기에 추가한다.
NOT_TEXT_RE = re.compile(
    r"image|audio|tts|live|embedding|robotics|computer-use|realtime|transcribe|search|codex|instruct"
)
DATED_SNAPSHOT_RE = re.compile(r"-\d{4}-\d{2}-\d{2}$")


async def _list_gemini(api_key: str) -> list[dict]:
    client = genai.Client(api_key=api_key, http_options={"timeout": TIMEOUT_SECONDS * 1000})
    models = []
    async for model in await client.aio.models.list(config={"page_size": 1000}):
        model_id = (model.name or "").removeprefix("models/")
        if (
            model_id.startswith("gemini-")
            and "generateContent" in (model.supported_actions or [])
            and not NOT_TEXT_RE.search(model_id)
        ):
            models.append({"id": model_id, "name": model.display_name or model_id})
    return models


async def _list_openai(api_key: str) -> list[dict]:
    async with httpx.AsyncClient(timeout=TIMEOUT_SECONDS) as client:
        response = await client.get(OPENAI_MODELS_URL, headers={"Authorization": f"Bearer {api_key}"})
    if response.status_code != 200:
        raise OpenAIError(response.status_code, error_message(response.content))
    models = sorted(response.json()["data"], key=lambda m: m.get("created", 0), reverse=True)
    return [
        {"id": m["id"], "name": m["id"]}
        for m in models
        if m["id"].startswith("gpt-") and not NOT_TEXT_RE.search(m["id"]) and not DATED_SNAPSHOT_RE.search(m["id"])
    ]


async def list_models(provider: str, api_keys: list[str]) -> list[dict]:
    """키를 순서대로 시도해 처음 성공한 목록을 돌려준다(Gemini는 앞쪽 키가 만료돼 있을 수 있다)."""
    fetch = {"gemini": _list_gemini, "openai": _list_openai, "claude": claude_client.list_models}[provider]
    last_error: Exception = ValueError("API 키가 없습니다.")
    for api_key in api_keys:
        try:
            return await fetch(api_key)
        except Exception as exc:
            last_error = exc
    raise last_error
