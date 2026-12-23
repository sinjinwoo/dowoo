package io.dedyn.jwlabs.dowoo.settings.service;

import io.dedyn.jwlabs.dowoo.auth.service.CurrentUserProvider;
import io.dedyn.jwlabs.dowoo.common.exception.ApiException;
import io.dedyn.jwlabs.dowoo.common.response.ApiResponse;
import io.dedyn.jwlabs.dowoo.settings.crypto.ApiKeyCipher;
import io.dedyn.jwlabs.dowoo.settings.dto.ProviderModel;
import io.dedyn.jwlabs.dowoo.settings.entity.ApiKey;
import io.dedyn.jwlabs.dowoo.settings.repository.ApiKeyRepository;
import io.dedyn.jwlabs.dowoo.settings.repository.ApiKeySettingRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 저장된 키로 쓸 수 있는 모델 목록을 AI API(POST /internal/models)에서 받아온다. */
@Service
public class ProviderModelService {

    private final ApiKeySettingRepository apiKeySettingRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final ApiKeyCipher apiKeyCipher;
    private final CurrentUserProvider currentUserProvider;
    private final RestClient restClient;

    public ProviderModelService(
            ApiKeySettingRepository apiKeySettingRepository,
            ApiKeyRepository apiKeyRepository,
            ApiKeyCipher apiKeyCipher,
            CurrentUserProvider currentUserProvider,
            @Value("${app.ai-api-base-url}") String aiApiBaseUrl,
            @Value("${app.internal-token}") String internalToken) {
        this.apiKeySettingRepository = apiKeySettingRepository;
        this.apiKeyRepository = apiKeyRepository;
        this.apiKeyCipher = apiKeyCipher;
        this.currentUserProvider = currentUserProvider;
        // HTTP/1.1 고정 이유는 HttpCrawlClient 참고(uvicorn이 HTTP/2 업그레이드를 못 받음).
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build());
        requestFactory.setReadTimeout(Duration.ofSeconds(40));
        this.restClient = RestClient.builder()
                .baseUrl(aiApiBaseUrl)
                .defaultHeader("X-Internal-Token", internalToken)
                .requestFactory(requestFactory)
                .build();
    }

    public List<ProviderModel> list(String provider) {
        UUID userId = currentUserProvider.currentUserId();
        List<String> encryptedKeys = "gemini".equals(provider)
                ? apiKeyRepository.findByUserIdOrderByKeyOrderAsc(userId).stream().map(ApiKey::getEncryptedKey).toList()
                : apiKeySettingRepository.findByUserId(userId)
                        .map(setting -> setting.singleKey(provider)).stream().toList();
        if (encryptedKeys.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "NO_API_KEY", "저장된 API 키가 없습니다.");
        }
        List<String> keys = encryptedKeys.stream().map(apiKeyCipher::decrypt).toList();
        try {
            return restClient.post()
                    .uri("/internal/models")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("provider", provider, "apiKeys", keys))
                    .retrieve()
                    .body(new ParameterizedTypeReference<ApiResponse<List<ProviderModel>>>() {
                    })
                    .data();
        } catch (RestClientResponseException e) {
            ApiResponse<Void> body = e.getResponseBodyAs(new ParameterizedTypeReference<ApiResponse<Void>>() {
            });
            throw new ApiException(HttpStatus.BAD_GATEWAY, "UPSTREAM_ERROR",
                    body != null ? body.message() : "모델 목록을 불러오지 못했습니다.");
        } catch (Exception e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AI_API_UNAVAILABLE",
                    "모델 목록을 불러오지 못했습니다.");
        }
    }
}
