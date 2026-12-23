package io.dedyn.jwlabs.dowoo.settings.service;

import io.dedyn.jwlabs.dowoo.auth.service.CurrentUserProvider;
import io.dedyn.jwlabs.dowoo.common.exception.ApiException;
import io.dedyn.jwlabs.dowoo.common.response.ApiResponse;
import io.dedyn.jwlabs.dowoo.settings.crypto.ApiKeyCipher;
import io.dedyn.jwlabs.dowoo.settings.dto.ClaudeModel;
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

/** 저장된 Claude 키로 쓸 수 있는 모델 목록을 AI API(POST /internal/claude/models)에서 받아온다. */
@Service
public class ClaudeModelService {

    private final ApiKeySettingRepository apiKeySettingRepository;
    private final ApiKeyCipher apiKeyCipher;
    private final CurrentUserProvider currentUserProvider;
    private final RestClient restClient;

    public ClaudeModelService(
            ApiKeySettingRepository apiKeySettingRepository,
            ApiKeyCipher apiKeyCipher,
            CurrentUserProvider currentUserProvider,
            @Value("${app.ai-api-base-url}") String aiApiBaseUrl,
            @Value("${app.internal-token}") String internalToken) {
        this.apiKeySettingRepository = apiKeySettingRepository;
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

    public List<ClaudeModel> list() {
        String encryptedKey = apiKeySettingRepository.findByUserId(currentUserProvider.currentUserId())
                .map(setting -> setting.singleKey("claude"))
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "NO_API_KEY", "Claude API 키가 없습니다."));
        try {
            return restClient.post()
                    .uri("/internal/claude/models")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("apiKey", apiKeyCipher.decrypt(encryptedKey)))
                    .retrieve()
                    .body(new ParameterizedTypeReference<ApiResponse<List<ClaudeModel>>>() {
                    })
                    .data();
        } catch (RestClientResponseException e) {
            ApiResponse<Void> body = e.getResponseBodyAs(new ParameterizedTypeReference<ApiResponse<Void>>() {
            });
            throw new ApiException(HttpStatus.BAD_GATEWAY, "UPSTREAM_ERROR",
                    body != null ? body.message() : "Claude 모델 목록을 불러오지 못했습니다.");
        } catch (Exception e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AI_API_UNAVAILABLE",
                    "Claude 모델 목록을 불러오지 못했습니다.");
        }
    }
}
