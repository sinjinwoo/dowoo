-- provider = 'claude'일 때 쓰는 Anthropic API 키(암호화). OpenAI처럼 키 하나만 쓴다.
ALTER TABLE api_key_settings ADD COLUMN claude_key TEXT;
