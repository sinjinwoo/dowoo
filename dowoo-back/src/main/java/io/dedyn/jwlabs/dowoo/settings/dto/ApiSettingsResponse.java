package io.dedyn.jwlabs.dowoo.settings.dto;

import java.util.List;
import java.util.UUID;

public record ApiSettingsResponse(
        String model,
        Integer thinkingBudget,
        List<String> modelOrder,
        List<String> customModels,
        List<ApiKeyItem> apiKeys,
        String provider,
        String openaiKey,
        String claudeKey
) {
    public record ApiKeyItem(UUID id, String masked, Integer order) {
    }
}
