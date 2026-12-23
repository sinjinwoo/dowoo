package io.dedyn.jwlabs.dowoo.settings.support;

import java.util.List;

/**
 * "자동" 모드(사용자가 특정 모델을 고르지 않았을 때) 번역 시 시도할 무료 티어 모델과 기본 순서(사용자가 넣고 뺄 수 있다).
 * ApiKeySettingsService(사용자별 순서 저장/검증)와 TranslateService(실제 번역 시 사용)가 이 목록
 * 하나만 참조하게 해서, 예전처럼 두 곳(+프론트 주석)에 따로 하드코딩되어 순서가 드리프트하는 일을 막는다.
 *
 * 유료 전용 모델(Pro/Gemini 4 Carbon·Argon 등)은 여기 넣지 않는다 -
 * 사용자가 model로 지정하거나 자동 목록에 직접 추가했을 때만 쓰인다.
 * 2026-11-13: gemini-4-hydrogen(Gemini 4 중 유일하게 무료 티어 제공), gemini-3.8-flash 추가 - 공식 가격 문서
 * (aistudio.google.com/docs/pricing)에서 둘 다 Free Tier "Free of charge" 확인. 실제 API 모델 목록(models.list)에
 * 없어 404가 나는 gemini-3-flash-preview와 지원 종료 예정인 gemini-2.5-flash(2026-12-01부터 3.5-flash-lite로
 * 라우팅)는 제거. gemini-3.5-flash는 문서 목록엔 없지만 API에는 존재해 유지한다(2026-11-13 확인).
 */
public final class DefaultModelOrder {

    public static final List<String> MODELS = List.of(
            "gemini-4-hydrogen", "gemini-3.8-flash", "gemini-3.5-flash-lite", "gemini-3.5-flash",
            "gemini-3.1-flash-lite", "gemini-3.6-flash");

    private static final String DELIMITER = ",";

    public static String serialize(List<String> order) {
        return String.join(DELIMITER, order);
    }

    /** 사용자가 직접 정한 목록은 넣고 뺀 그대로 쓰고, 정한 적이 없으면 기본 순서를 쓴다. */
    public static List<String> parseOrDefault(String raw) {
        return raw == null || raw.isBlank() ? MODELS : List.of(raw.split(DELIMITER));
    }

    private DefaultModelOrder() {
    }
}
