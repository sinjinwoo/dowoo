-- 자동 모드 목록을 사용자가 직접 넣고 뺄 수 있게 되면서, 읽을 때마다 하던 보정(지원 종료 모델 제거, 새 모델 뒤에 추가)을
-- 기존에 저장된 순서에 마지막으로 한 번만 적용한다. 이후로는 저장된 목록을 그대로 쓴다.
UPDATE api_key_settings SET model_order = (
    SELECT string_agg(m, ',' ORDER BY first_ord)
    FROM (
        SELECT m, min(ord) AS first_ord
        FROM unnest(string_to_array(model_order || ',gemini-4-hydrogen,gemini-3.8-flash,gemini-3.5-flash-lite,gemini-3.5-flash,gemini-3.1-flash-lite,gemini-3.6-flash', ',')) WITH ORDINALITY AS t(m, ord)
        WHERE m = ANY (string_to_array('gemini-4-hydrogen,gemini-3.8-flash,gemini-3.5-flash-lite,gemini-3.5-flash,gemini-3.1-flash-lite,gemini-3.6-flash', ','))
        GROUP BY m
    ) merged
)
WHERE model_order IS NOT NULL;
