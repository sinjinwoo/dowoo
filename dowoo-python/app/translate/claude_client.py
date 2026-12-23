import logging
from typing import AsyncIterator

import anthropic

logger = logging.getLogger("uvicorn.error")

# 번역문만 짧게 이어 쓰므로 생각(thinking)은 끈다 - 켜 두면 생각한 토큰도 출력 요금으로 청구된다.
# Sonnet 5.5는 disabled를 거부(400)하고 between_tools만 받는다. Haiku 5.5는 disabled를 받는다.
# 그 밖의 모델(Sonnet 5.6, Opus 5.5 등)은 끌 수 없어 effort를 low로 낮춘다.
MAX_TOKENS = 64000
REFUSAL_FALLBACK_BETA = "server-side-fallback-2026-07-01"


class ClaudeError(Exception):
    def __init__(self, status_code: int, message: str):
        super().__init__(message)
        self.status_code = status_code


def _request_options(model: str) -> dict:
    # 안전 분류기가 거절하면(stop_reason=refusal) 서버가 알아서 다른 모델로 이어서 번역한다.
    fallback = {"betas": [REFUSAL_FALLBACK_BETA], "fallbacks": "default"}
    if "sonnet-5-5" in model:
        return {"thinking": {"type": "between_tools"}, **fallback}
    if "sonnet-5-6" in model:
        return {"output_config": {"effort": "low"}, **fallback}
    if "haiku" in model:
        return {"thinking": {"type": "disabled"}}
    return {"output_config": {"effort": "low"}}


async def list_models(api_key: str) -> list[dict]:
    """이 키로 쓸 수 있는 모델 목록(최신순)."""
    try:
        async with anthropic.AsyncAnthropic(api_key=api_key, timeout=15.0, max_retries=1) as client:
            return [{"id": m.id, "name": m.display_name} async for m in client.models.list()]
    except anthropic.APIStatusError as exc:
        raise ClaudeError(exc.status_code, exc.message) from exc
    except anthropic.APIConnectionError as exc:
        raise ClaudeError(502, f"Anthropic 서버에 연결하지 못했습니다: {exc}") from exc


async def stream_text(model: str, api_key: str, instructions: str, text: str) -> AsyncIterator[str]:
    client = anthropic.AsyncAnthropic(api_key=api_key)
    try:
        async with client.beta.messages.stream(
            model=model,
            max_tokens=MAX_TOKENS,
            system=instructions,
            messages=[{"role": "user", "content": text}],
            **_request_options(model),
        ) as stream:
            async for delta in stream.text_stream:
                yield delta
            final = await stream.get_final_message()
    except anthropic.APIStatusError as exc:  # 스트림 도중 오류 이벤트도 여기로 온다(status_code 200).
        raise ClaudeError(exc.status_code, exc.message) from exc
    except anthropic.APIConnectionError as exc:
        raise ClaudeError(502, f"Anthropic 서버에 연결하지 못했습니다: {exc}") from exc
    finally:
        await client.close()

    # 크레딧이 얼마나 드는지 docker logs로 바로 볼 수 있게 남긴다.
    logger.info(
        "translate: claude usage model=%s input=%d output=%d stop=%s",
        final.model, final.usage.input_tokens, final.usage.output_tokens, final.stop_reason,
    )
    if final.stop_reason == "refusal":
        category = final.stop_details.category if final.stop_details else None
        raise ClaudeError(400, f"모델이 이 원문의 번역을 거절했습니다(분류: {category or '미상'}).")
    if final.stop_reason == "max_tokens":
        raise ClaudeError(400, "번역문이 최대 출력 길이를 넘어 잘렸습니다.")
