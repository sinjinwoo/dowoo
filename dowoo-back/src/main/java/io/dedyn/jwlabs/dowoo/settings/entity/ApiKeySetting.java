package io.dedyn.jwlabs.dowoo.settings.entity;

import io.dedyn.jwlabs.dowoo.auth.entity.User;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "api_key_settings")
@Getter
@Setter
@NoArgsConstructor
public class ApiKeySetting {

    @Id
    @GeneratedValue
    private UUID id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, unique = true)
    private User user;

    private String model;

    @Column(name = "thinking_budget")
    private Integer thinkingBudget;

    // 콤마로 구분된 모델 id 목록("자동" 모드에서 시도할 순서). NULL이면 DefaultModelOrder.MODELS를 쓴다.
    @Column(name = "model_order")
    private String modelOrder;

    @Column(name = "custom_models")
    private String customModels;

    // "gemini"(아래 api_keys 로테이션), "openai"(openaiKey 하나) 또는 "claude"(claudeKey 하나).
    @Column(nullable = false)
    private String provider = "gemini";

    @Column(name = "openai_key", columnDefinition = "text")
    private String openaiKey;

    @Column(name = "claude_key", columnDefinition = "text")
    private String claudeKey;

    /** 키 하나만 쓰는 프로바이더(openai/claude)의 암호화된 키. */
    public String singleKey(String provider) {
        return "claude".equals(provider) ? claudeKey : openaiKey;
    }

    public void setSingleKey(String provider, String encryptedKey) {
        if ("claude".equals(provider)) {
            claudeKey = encryptedKey;
        } else {
            openaiKey = encryptedKey;
        }
    }

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;
}
