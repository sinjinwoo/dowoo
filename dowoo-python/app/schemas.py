from typing import List, Literal, Optional

from pydantic import BaseModel


class CrawlRequest(BaseModel):
    url: str


class ModelsRequest(BaseModel):
    provider: Literal["gemini", "openai", "claude"]
    apiKeys: List[str]


class TranslateRequest(BaseModel):
    provider: Literal["gemini", "openai", "claude"] = "gemini"
    apiKeys: List[str]
    models: List[str]
    thinkingBudget: Optional[int] = None
    systemPrompt: str
    translationNote: Optional[str] = ""
    originalText: str
    title: Optional[str] = ""
