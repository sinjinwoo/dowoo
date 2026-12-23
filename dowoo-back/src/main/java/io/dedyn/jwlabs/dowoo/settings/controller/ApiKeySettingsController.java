package io.dedyn.jwlabs.dowoo.settings.controller;

import io.dedyn.jwlabs.dowoo.common.response.ApiResponse;
import io.dedyn.jwlabs.dowoo.settings.dto.ApiKeyAppendRequest;
import io.dedyn.jwlabs.dowoo.settings.dto.ApiKeyBulkAppendRequest;
import io.dedyn.jwlabs.dowoo.settings.dto.ApiSettingsResponse;
import io.dedyn.jwlabs.dowoo.settings.dto.ApiSettingsUpdateRequest;
import io.dedyn.jwlabs.dowoo.settings.dto.ProviderModel;
import io.dedyn.jwlabs.dowoo.settings.service.ApiKeySettingsService;
import io.dedyn.jwlabs.dowoo.settings.service.ProviderModelService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/settings/api")
@RequiredArgsConstructor
public class ApiKeySettingsController {

    private final ApiKeySettingsService apiKeySettingsService;
    private final ProviderModelService providerModelService;

    @GetMapping
    public ResponseEntity<ApiResponse<ApiSettingsResponse>> get() {
        return ResponseEntity.ok(ApiResponse.success(200, apiKeySettingsService.get(), "조회 성공"));
    }

    @PutMapping
    public ResponseEntity<ApiResponse<ApiSettingsResponse>> replace(
            @Valid @RequestBody ApiSettingsUpdateRequest request) {
        return ResponseEntity.ok(ApiResponse.success(200, apiKeySettingsService.replace(request), "저장되었습니다."));
    }

    @GetMapping("/provider/{provider:gemini|openai|claude}/models")
    public ResponseEntity<ApiResponse<List<ProviderModel>>> providerModels(@PathVariable String provider) {
        return ResponseEntity.ok(ApiResponse.success(200, providerModelService.list(provider), "조회 성공"));
    }

    @PutMapping("/models/{modelId}")
    public ResponseEntity<ApiResponse<ApiSettingsResponse>> addCustomModel(@PathVariable String modelId) {
        return ResponseEntity.ok(ApiResponse.success(200, apiKeySettingsService.addCustomModel(modelId), "모델이 추가되었습니다."));
    }

    @DeleteMapping("/models/{modelId}")
    public ResponseEntity<ApiResponse<ApiSettingsResponse>> deleteCustomModel(@PathVariable String modelId) {
        return ResponseEntity.ok(ApiResponse.success(200, apiKeySettingsService.deleteCustomModel(modelId), "모델이 삭제되었습니다."));
    }

    @PutMapping("/provider/{provider}")
    public ResponseEntity<ApiResponse<ApiSettingsResponse>> changeProvider(@PathVariable String provider) {
        return ResponseEntity.ok(ApiResponse.success(200, apiKeySettingsService.changeProvider(provider), "저장되었습니다."));
    }

    // 키 하나만 쓰는 프로바이더: /openai-key, /claude-key
    @PutMapping("/{provider:openai|claude}-key")
    public ResponseEntity<ApiResponse<ApiSettingsResponse>> saveSingleKey(
            @PathVariable String provider, @Valid @RequestBody ApiKeyAppendRequest request) {
        return ResponseEntity.ok(ApiResponse.success(200, apiKeySettingsService.saveSingleKey(provider, request.apiKey()), "저장되었습니다."));
    }

    @DeleteMapping("/{provider:openai|claude}-key")
    public ResponseEntity<ApiResponse<ApiSettingsResponse>> deleteSingleKey(@PathVariable String provider) {
        return ResponseEntity.ok(ApiResponse.success(200, apiKeySettingsService.deleteSingleKey(provider), "삭제되었습니다."));
    }

    @PostMapping("/keys")
    public ResponseEntity<ApiResponse<ApiSettingsResponse>> appendKey(@Valid @RequestBody ApiKeyAppendRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(201, apiKeySettingsService.appendKey(request.apiKey()), "키가 추가되었습니다."));
    }

    @PostMapping("/keys/bulk")
    public ResponseEntity<ApiResponse<ApiSettingsResponse>> appendKeys(
            @Valid @RequestBody ApiKeyBulkAppendRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(201, apiKeySettingsService.appendKeys(request.apiKeys()), "키가 추가되었습니다."));
    }

    @DeleteMapping("/keys/{keyId}")
    public ResponseEntity<ApiResponse<Void>> deleteKey(@PathVariable UUID keyId) {
        apiKeySettingsService.deleteKey(keyId);
        return ResponseEntity.ok(ApiResponse.<Void>success(200, null, "삭제되었습니다."));
    }
}
