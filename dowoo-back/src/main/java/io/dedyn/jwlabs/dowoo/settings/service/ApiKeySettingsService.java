package io.dedyn.jwlabs.dowoo.settings.service;

import io.dedyn.jwlabs.dowoo.auth.entity.User;
import io.dedyn.jwlabs.dowoo.auth.repository.UserRepository;
import io.dedyn.jwlabs.dowoo.auth.service.CurrentUserProvider;
import io.dedyn.jwlabs.dowoo.common.exception.ApiException;
import io.dedyn.jwlabs.dowoo.settings.crypto.ApiKeyCipher;
import io.dedyn.jwlabs.dowoo.settings.dto.ApiSettingsResponse;
import io.dedyn.jwlabs.dowoo.settings.dto.ApiSettingsUpdateRequest;
import io.dedyn.jwlabs.dowoo.settings.entity.ApiKey;
import io.dedyn.jwlabs.dowoo.settings.entity.ApiKeySetting;
import io.dedyn.jwlabs.dowoo.settings.repository.ApiKeyRepository;
import io.dedyn.jwlabs.dowoo.settings.repository.ApiKeySettingRepository;
import io.dedyn.jwlabs.dowoo.settings.support.DefaultModelOrder;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class ApiKeySettingsService {

    private static final Pattern ASCII_PRINTABLE = Pattern.compile("^[\\x21-\\x7E]+$");
    private static final Pattern MODEL_ID = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9._-]{0,99}");
    private static final Set<String> PROVIDERS = Set.of("gemini", "openai", "claude");

    private final ApiKeySettingRepository apiKeySettingRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final ApiKeyCipher apiKeyCipher;
    private final CurrentUserProvider currentUserProvider;
    private final UserRepository userRepository;

    @Transactional(readOnly = true)
    public ApiSettingsResponse get() {
        UUID userId = currentUserProvider.currentUserId();
        ApiKeySetting setting = apiKeySettingRepository.findByUserId(userId).orElse(null);
        List<ApiSettingsResponse.ApiKeyItem> items = apiKeyRepository.findByUserIdOrderByKeyOrderAsc(userId).stream()
                .map(k -> new ApiSettingsResponse.ApiKeyItem(
                        k.getId(), mask(apiKeyCipher.decrypt(k.getEncryptedKey())), k.getKeyOrder()))
                .toList();
        return new ApiSettingsResponse(
                setting != null ? setting.getModel() : null,
                setting != null ? setting.getThinkingBudget() : null,
                DefaultModelOrder.parseOrDefault(setting != null ? setting.getModelOrder() : null),
                customModels(setting),
                items,
                setting != null ? setting.getProvider() : "gemini",
                maskedSingleKey(setting, "openai"),
                maskedSingleKey(setting, "claude"));
    }

    private String maskedSingleKey(ApiKeySetting setting, String provider) {
        String encrypted = setting != null ? setting.singleKey(provider) : null;
        return encrypted != null ? mask(apiKeyCipher.decrypt(encrypted)) : null;
    }

    @Transactional
    public ApiSettingsResponse replace(ApiSettingsUpdateRequest request) {
        if (request.apiKeys() != null) {
            for (String key : request.apiKeys()) {
                if (!ASCII_PRINTABLE.matcher(key).matches()) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_API_KEY_FORMAT",
                            "API 키에 사용할 수 없는 문자가 포함되어 있습니다.");
                }
            }
        }
        if (request.modelOrder() != null && !isValidModelOrder(request.modelOrder())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_MODEL_ORDER",
                    "자동 모델 순서에 중복되거나 형식이 잘못된 모델 ID가 있습니다.");
        }

        UUID userId = currentUserProvider.currentUserId();
        User user = lockSettingsOwner(userId);
        ApiKeySetting setting = findOrCreateSetting(userId, user);
        setting.setModel(request.model());
        setting.setThinkingBudget(request.thinkingBudget());
        if (request.modelOrder() != null) {
            // 빈 목록은 "기본 순서로 되돌리기" - NULL로 두면 이후 기본 목록이 바뀌어도 따라간다.
            setting.setModelOrder(request.modelOrder().isEmpty()
                    ? null : DefaultModelOrder.serialize(request.modelOrder()));
        }
        setting.setUpdatedAt(OffsetDateTime.now());
        apiKeySettingRepository.save(setting);

        if (request.apiKeys() != null) {
            apiKeyRepository.deleteByUserId(userId);
            apiKeyRepository.flush();

            List<ApiKey> newKeys = new ArrayList<>();
            for (int i = 0; i < request.apiKeys().size(); i++) {
                ApiKey key = new ApiKey();
                key.setUser(user);
                key.setEncryptedKey(apiKeyCipher.encrypt(request.apiKeys().get(i)));
                key.setKeyOrder(i);
                key.setCreatedAt(OffsetDateTime.now());
                newKeys.add(key);
            }
            apiKeyRepository.saveAll(newKeys);
        }

        return get();
    }

    @Transactional
    public ApiSettingsResponse addCustomModel(String modelId) {
        if (!MODEL_ID.matcher(modelId).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_MODEL_ID",
                    "모델 ID는 영문 또는 숫자로 시작하고 최대 100자까지 입력할 수 있습니다.");
        }

        UUID userId = currentUserProvider.currentUserId();
        ApiKeySetting setting = findOrCreateSetting(userId, lockSettingsOwner(userId));
        List<String> models = new ArrayList<>(customModels(setting));
        if (!models.contains(modelId)) {
            models.add(modelId);
            saveCustomModels(setting, models);
        }
        return get();
    }

    @Transactional
    public ApiSettingsResponse deleteCustomModel(String modelId) {
        UUID userId = currentUserProvider.currentUserId();
        lockSettingsOwner(userId);
        ApiKeySetting setting = apiKeySettingRepository.findByUserId(userId).orElse(null);
        List<String> models = new ArrayList<>(customModels(setting));
        if (models.remove(modelId)) {
            if (modelId.equals(setting.getModel())) {
                setting.setModel(null);
            }
            saveCustomModels(setting, models);
        }
        return get();
    }

    @Transactional
    public ApiSettingsResponse changeProvider(String provider) {
        if (!PROVIDERS.contains(provider)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PROVIDER", "지원하지 않는 번역 프로바이더입니다.");
        }
        UUID userId = currentUserProvider.currentUserId();
        ApiKeySetting setting = findOrCreateSetting(userId, lockSettingsOwner(userId));
        if (!provider.equals(setting.getProvider())) {
            // 이전 프로바이더의 모델 ID로 새 프로바이더를 부르지 않도록 자동(기본 모델)으로 되돌린다.
            setting.setModel(null);
        }
        setting.setProvider(provider);
        setting.setUpdatedAt(OffsetDateTime.now());
        apiKeySettingRepository.save(setting);
        return get();
    }

    @Transactional
    public ApiSettingsResponse saveSingleKey(String provider, String rawKey) {
        if (!ASCII_PRINTABLE.matcher(rawKey).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_API_KEY_FORMAT",
                    "API 키에 사용할 수 없는 문자가 포함되어 있습니다.");
        }
        UUID userId = currentUserProvider.currentUserId();
        ApiKeySetting setting = findOrCreateSetting(userId, lockSettingsOwner(userId));
        setting.setSingleKey(provider, apiKeyCipher.encrypt(rawKey));
        setting.setUpdatedAt(OffsetDateTime.now());
        apiKeySettingRepository.save(setting);
        return get();
    }

    @Transactional
    public ApiSettingsResponse deleteSingleKey(String provider) {
        apiKeySettingRepository.findByUserId(currentUserProvider.currentUserId()).ifPresent(setting -> {
            setting.setSingleKey(provider, null);
            setting.setUpdatedAt(OffsetDateTime.now());
            apiKeySettingRepository.save(setting);
        });
        return get();
    }

    private boolean isValidModelOrder(List<String> order) {
        return order.stream().allMatch(id -> MODEL_ID.matcher(id).matches())
                && order.stream().distinct().count() == order.size();
    }

    private User lockSettingsOwner(UUID userId) {
        // The user row exists even before the first settings write.
        return userRepository.findByIdForUpdate(userId).orElseThrow(() ->
                new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "인증이 필요합니다."));
    }

    private ApiKeySetting findOrCreateSetting(UUID userId, User user) {
        return apiKeySettingRepository.findByUserId(userId).orElseGet(() -> {
            ApiKeySetting setting = new ApiKeySetting();
            setting.setUser(user);
            return setting;
        });
    }

    private List<String> customModels(ApiKeySetting setting) {
        return setting == null || setting.getCustomModels() == null
                ? List.of()
                : List.of(setting.getCustomModels().split(","));
    }

    private void saveCustomModels(ApiKeySetting setting, List<String> models) {
        setting.setCustomModels(models.isEmpty() ? null : String.join(",", models));
        setting.setUpdatedAt(OffsetDateTime.now());
        apiKeySettingRepository.save(setting);
    }

    @Transactional
    public void deleteKey(UUID keyId) {
        apiKeyRepository.deleteByIdAndUserId(keyId, currentUserProvider.currentUserId());
    }

    /** 기존 키는 마스킹된 값만 조회 가능해 PUT(전체 교체)으로는 재입력 없이 추가할 수 없다 - 한 개만 이어붙이는 용도. */
    @Transactional
    public ApiSettingsResponse appendKey(String rawKey) {
        if (!ASCII_PRINTABLE.matcher(rawKey).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_API_KEY_FORMAT",
                    "API 키에 사용할 수 없는 문자가 포함되어 있습니다.");
        }
        UUID userId = currentUserProvider.currentUserId();
        int nextOrder = apiKeyRepository.findByUserIdOrderByKeyOrderAsc(userId).size();

        ApiKey key = new ApiKey();
        key.setUser(userRepository.getReferenceById(userId));
        key.setEncryptedKey(apiKeyCipher.encrypt(rawKey));
        key.setKeyOrder(nextOrder);
        key.setCreatedAt(OffsetDateTime.now());
        apiKeyRepository.save(key);

        return get();
    }

    /** 한 번에 여러 줄 붙여넣기로 입력된 키를 순서 그대로(로테이션 순번) 이어붙인다. */
    @Transactional
    public ApiSettingsResponse appendKeys(List<String> rawKeys) {
        for (String key : rawKeys) {
            if (!ASCII_PRINTABLE.matcher(key).matches()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_API_KEY_FORMAT",
                        "API 키에 사용할 수 없는 문자가 포함되어 있습니다.");
            }
        }

        UUID userId = currentUserProvider.currentUserId();
        User userRef = userRepository.getReferenceById(userId);
        int nextOrder = apiKeyRepository.findByUserIdOrderByKeyOrderAsc(userId).size();
        OffsetDateTime now = OffsetDateTime.now();

        List<ApiKey> newKeys = new ArrayList<>();
        for (int i = 0; i < rawKeys.size(); i++) {
            ApiKey key = new ApiKey();
            key.setUser(userRef);
            key.setEncryptedKey(apiKeyCipher.encrypt(rawKeys.get(i)));
            key.setKeyOrder(nextOrder + i);
            key.setCreatedAt(now);
            newKeys.add(key);
        }
        apiKeyRepository.saveAll(newKeys);

        return get();
    }

    private String mask(String rawKey) {
        if (rawKey.length() <= 8) {
            return "*".repeat(rawKey.length());
        }
        return rawKey.substring(0, 4) + "*".repeat(rawKey.length() - 8) + rawKey.substring(rawKey.length() - 4);
    }
}
