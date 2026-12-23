import json

from fastapi import APIRouter, Depends, HTTPException
from fastapi.responses import StreamingResponse

from app.auth import require_internal_token
from app.response import success_envelope
from app.schemas import ClaudeModelsRequest, TranslateRequest
from app.translate import claude_client
from app.translate.gemini_client import translate_stream

router = APIRouter(prefix="/internal", tags=["translate"])


def _format_sse(event: str, data: dict) -> str:
    return f"event: {event}\ndata: {json.dumps(data, ensure_ascii=False)}\n\n"


@router.post("/claude/models", dependencies=[Depends(require_internal_token)])
async def claude_models(request: ClaudeModelsRequest):
    try:
        models = await claude_client.list_models(request.apiKey)
    except claude_client.ClaudeError as exc:
        # Anthropic의 401을 그대로 넘기면 프론트가 로그인 만료로 오해하므로 항상 502로 보낸다.
        raise HTTPException(
            status_code=502,
            detail={"code": "UPSTREAM_ERROR", "message": f"Claude 모델 목록을 불러오지 못했습니다: {exc}"},
        ) from exc
    return success_envelope(200, models, "조회 성공")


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
