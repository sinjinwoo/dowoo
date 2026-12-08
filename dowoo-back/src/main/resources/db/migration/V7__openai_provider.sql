-- 번역 프로바이더 선택(gemini/openai)과 OpenAI 키. OpenAI는 무료 한도가 없고 한도도 조직 단위라
-- 키 로테이션이 의미 없어 키는 하나만 둔다(ApiKeyCipher로 암호화해 저장).
ALTER TABLE api_key_settings ADD COLUMN provider VARCHAR(20) NOT NULL DEFAULT 'gemini';
ALTER TABLE api_key_settings ADD COLUMN openai_key TEXT;
