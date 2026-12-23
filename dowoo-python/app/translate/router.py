import asyncio
import json

from fastapi import APIRouter, Depends, HTTPException
from fastapi.responses import StreamingResponse

from app.auth import require_internal_token
from app.response import success_envelope
from app.schemas import ModelsRequest, TranslateRequest
from app.translate.gemini_client import translate_stream
from app.translate.models import list_models

router = APIRouter(prefix="/internal", tags=["translate"])


def _format_sse(event: str, data: dict) -> str:
    return f"event: {event}\ndata: {json.dumps(data, ensure_ascii=False)}\n\n"


@router.post("/models", dependencies=[Depends(require_internal_token)])
async def models(request: ModelsRequest):
    try:
        # Core API 읽기 타임아웃(40초)보다 먼저 끝낸다.
        async with asyncio.timeout(30):
            found = await list_models(request.provider, request.apiKeys)
    except Exception as exc:
        # 업스트림의 401을 그대로 넘기면 프론트가 로그인 만료로 오해하므로 항상 502로 보낸다.
        reason = "응답 시간 초과" if isinstance(exc, TimeoutError) else getattr(exc, "message", None) or str(exc)
        raise HTTPException(
            status_code=502,
            detail={"code": "UPSTREAM_ERROR", "message": f"모델 목록을 불러오지 못했습니다: {reason}"},
        ) from exc
    return success_envelope(200, found, "조회 성공")


@router.post("/translate/stream", dependencies=[Depends(require_internal_token)])
async def translate(request: TranslateRequest):
    async def event_source():
        async for item in translate_stream(
            api_keys=request.apiKeys,
            models=request.models,
            system_prompt=request.systemPrompt,
            translation_note=request.translationNote or "",
            original_text=request.originalText,
            thinking_budget=request.thinkingBudget,
            provider=request.provider,
            title=request.title or "",
        ):
            yield _format_sse(item["event"], item["data"])

    return StreamingResponse(event_source(), media_type="text/event-stream")
