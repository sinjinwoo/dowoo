package io.dedyn.jwlabs.dowoo.book.service;

import io.dedyn.jwlabs.dowoo.auth.service.CurrentUserProvider;
import io.dedyn.jwlabs.dowoo.book.entity.Chapter;
import io.dedyn.jwlabs.dowoo.book.repository.ChapterRepository;
import io.dedyn.jwlabs.dowoo.common.exception.ApiException;
import io.dedyn.jwlabs.dowoo.library.entity.Novel;
import io.dedyn.jwlabs.dowoo.library.entity.Prompt;
import io.dedyn.jwlabs.dowoo.library.repository.NovelRepository;
import io.dedyn.jwlabs.dowoo.library.repository.PromptRepository;
import io.dedyn.jwlabs.dowoo.library.support.DefaultPrompts;
import io.dedyn.jwlabs.dowoo.settings.crypto.ApiKeyCipher;
import io.dedyn.jwlabs.dowoo.settings.entity.ApiKey;
import io.dedyn.jwlabs.dowoo.settings.entity.ApiKeySetting;
import io.dedyn.jwlabs.dowoo.settings.repository.ApiKeyRepository;
import io.dedyn.jwlabs.dowoo.settings.repository.ApiKeySettingRepository;
import io.dedyn.jwlabs.dowoo.settings.support.DefaultModelOrder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** api-spec.md §7.1 구현 - AI API의 POST /internal/translate/stream(§9.2)을 호출해 SSE를 그대로 릴레이한다. */
@Service
public class TranslateService {

    // 내부망 커넥션 연결이라 짧게 잡아도 충분하다.
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    // 번역 스트림 유휴(idle) 타임아웃 - 전체 응답 시간이 아니라 "이 시간 동안 새 데이터가 하나도
    // 안 오면" 끊는다(긴 챕터는 정상적으로 몇 분씩 걸릴 수 있어 전체 시간에는 상한을 못 둠). 본문이
    // 아주 길면 Gemini가 첫 줄을 스트리밍하기 전까지 "생각"만 하는 구간(하트비트 없음)이 몇 분씩
    // 걸릴 수 있어 넉넉하게 잡는다(docs/troubleshooting/18 참고).
    private static final Duration IDLE_TIMEOUT = Duration.ofSeconds(300);
    // 브라우저 연결 끊김 감지용 하트비트 간격. 서블릿은 실제로 무언가를 써봐야 클라이언트가 떠난 걸
    // 알 수 있는데, 모델이 첫 줄을 내기 전(수십 초~수 분)에는 보낼 게 없어 끊김을 못 알아채고
    // Gemini 호출이 계속 돌았다. 주기적으로 SSE 주석을 보내 몇 초 안에 끊김을 감지하고 즉시 중단한다.
    private static final long HEARTBEAT_SECONDS = 2;
    // 키 하나만 쓰는 프로바이더에서 모델을 고르지 않았을 때 쓰는 모델.
    // OpenAI는 가장 싸고 빠른 Luna, Claude는 사용자가 고른 Sonnet의 최신 버전.
    private static final Map<String, String> DEFAULT_SINGLE_KEY_MODELS =
            Map.of("openai", "gpt-6-luna", "claude", "claude-sonnet-5-6");

    private final ChapterRepository chapterRepository;
    private final NovelRepository novelRepository;
    private final PromptRepository promptRepository;
    private final ApiKeySettingRepository apiKeySettingRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final ApiKeyCipher apiKeyCipher;
    private final CurrentUserProvider currentUserProvider;
    private final JsonMapper objectMapper;
    private final String aiApiBaseUrl;
    private final String internalToken;

    // 챕터별로 진행 중인 번역. 같은 챕터에 새 요청이 오면(새로고침/재시도) 이전 번역을 즉시 끊고
    // 새 요청이 이어받는다 - 끊긴 이전 번역은 저장하지 않아 새 번역 결과를 덮어쓰지 못한다.
    private final Map<UUID, ActiveTranslation> activeTranslations = new ConcurrentHashMap<>();

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService watchdogScheduler = Executors.newSingleThreadScheduledExecutor();
    // HTTP/2 cleartext 업그레이드 시도가 uvicorn(HTTP/1.1 전용)과 충돌하는 문제 회피 (HttpCrawlClient 참고).
    // 번역은 스트리밍이라 전체 응답 시간에 상한을 걸 수 없으므로(긴 챕터는 정상적으로 몇 분씩 걸림),
    // connectTimeout만 짧게 걸고 "얼마나 오래 걸리는지"가 아니라 "얼마나 오래 새 데이터가 안 오는지"는
    // relaySse의 유휴(idle) 타임아웃 워치독으로 별도 처리한다.
    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(CONNECT_TIMEOUT)
            .build();

    public TranslateService(
            ChapterRepository chapterRepository,
            NovelRepository novelRepository,
            PromptRepository promptRepository,
            ApiKeySettingRepository apiKeySettingRepository,
            ApiKeyRepository apiKeyRepository,
            ApiKeyCipher apiKeyCipher,
            CurrentUserProvider currentUserProvider,
            JsonMapper objectMapper,
            @Value("${app.ai-api-base-url}") String aiApiBaseUrl,
            @Value("${app.internal-token}") String internalToken) {
        this.chapterRepository = chapterRepository;
        this.novelRepository = novelRepository;
        this.promptRepository = promptRepository;
        this.apiKeySettingRepository = apiKeySettingRepository;
        this.apiKeyRepository = apiKeyRepository;
        this.apiKeyCipher = apiKeyCipher;
        this.currentUserProvider = currentUserProvider;
        this.objectMapper = objectMapper;
        this.aiApiBaseUrl = aiApiBaseUrl;
        this.internalToken = internalToken;
    }

    public SseEmitter translate(UUID novelId, UUID chapterId) {
        UUID userId = currentUserProvider.currentUserId();

        Novel novel = novelRepository.findByIdAndUserId(novelId, userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "소설을 찾을 수 없습니다."));
        Chapter chapter = chapterRepository.findByIdAndNovelId(chapterId, novelId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "챕터를 찾을 수 없습니다."));

        ApiKeySetting setting = apiKeySettingRepository.findByUserId(userId).orElse(null);
        String provider = setting != null ? setting.getProvider() : "gemini";
        List<String> decryptedKeys;
        List<String> models;
        if (DEFAULT_SINGLE_KEY_MODELS.containsKey(provider)) {
            String encryptedKey = setting.singleKey(provider);
            if (encryptedKey == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "NO_API_KEY",
                        "번역에 사용할 " + ("claude".equals(provider) ? "Claude" : "OpenAI")
                                + " API 키가 없습니다. 설정 화면에서 API 키를 입력해주세요.");
            }
            decryptedKeys = List.of(apiKeyCipher.decrypt(encryptedKey));
            models = List.of(StringUtils.hasText(setting.getModel())
                    ? setting.getModel() : DEFAULT_SINGLE_KEY_MODELS.get(provider));
        } else {
            List<ApiKey> apiKeys = apiKeyRepository.findByUserIdOrderByKeyOrderAsc(userId);
            if (apiKeys.isEmpty()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "NO_API_KEY",
                        "번역에 사용할 API 키가 없습니다. 설정 화면에서 API 키를 입력해주세요.");
            }
            decryptedKeys = apiKeys.stream().map(k -> apiKeyCipher.decrypt(k.getEncryptedKey())).toList();
            // 사용자가 모델을 명시했으면 그 모델만 시도(실패하면 그대로 실패) - 아니면 무료 친화적 모델을
            // (사용자가 설정 화면에서 커스텀했으면 그 순서로, 아니면 DefaultModelOrder 기본 순서로) 시도.
            models = (setting != null && StringUtils.hasText(setting.getModel()))
                    ? List.of(setting.getModel())
                    : DefaultModelOrder.parseOrDefault(setting != null ? setting.getModelOrder() : null);
        }
        Integer thinkingBudget = setting != null ? setting.getThinkingBudget() : null;

        Prompt prompt = resolveEffectivePrompt(userId, novel.getPromptId());
        String systemPrompt = (prompt != null && StringUtils.hasText(prompt.getSystemPrompt()))
                ? prompt.getSystemPrompt() : DefaultPrompts.SYSTEM_PROMPT;
        String translationNote = prompt != null && prompt.getTranslationNote() != null ? prompt.getTranslationNote() : "";

        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("provider", provider);
        requestBody.put("apiKeys", decryptedKeys);
        requestBody.put("models", models);
        requestBody.put("thinkingBudget", thinkingBudget);
        requestBody.put("systemPrompt", systemPrompt);
        requestBody.put("translationNote", translationNote);
        requestBody.put("originalText", chapter.getOriginalText());
        // 붙여넣기 챕터의 제목은 본문 앞 10자를 자른 것이라 제목으로 번역하지 않는다.
        if (!"pasted".equals(novel.getSiteName())) {
            requestBody.put("title", chapter.getTitle());
        }

        SseEmitter emitter = new SseEmitter(0L);
        ActiveTranslation job = new ActiveTranslation();
        ActiveTranslation previous = activeTranslations.put(chapterId, job);
        if (previous != null) {
            previous.supersede();
        }
        executor.submit(() -> {
            try {
                streamFromAiApi(emitter, requestBody, novelId, chapterId, job);
            } finally {
                activeTranslations.remove(chapterId, job);
            }
        });
        return emitter;
    }

    /**
     * novel.promptId가 있으면 그 프롬프트를, 없으면("기본 프롬프트 사용" 상태) 사용자의 기본
     * 프롬프트 행을 찾는다. 기본 프롬프트 행 자체가 없는 예외적 상황(레거시 데이터 누락 등)에도
     * 번역 자체는 막히면 안 되므로, null을 반환해 호출부가 DefaultPrompts.SYSTEM_PROMPT 상수로
     * 최종 폴백하게 한다.
     */
    private Prompt resolveEffectivePrompt(UUID userId, UUID promptId) {
        if (promptId != null) {
            return promptRepository.findById(promptId).orElse(null);
        }
        return promptRepository.findByUserIdAndDefaultPromptTrue(userId).orElse(null);
    }

    private void streamFromAiApi(
            SseEmitter emitter, Map<String, Object> requestBody, UUID novelId, UUID chapterId, ActiveTranslation job) {
        try {
            String json = objectMapper.writeValueAsString(requestBody);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(aiApiBaseUrl + "/internal/translate/stream"))
                    .header("Content-Type", "application/json")
                    .header("X-Internal-Token", internalToken)
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();

            // send() 대신 sendAsync()로 보내 응답 헤더를 기다리는 동안에도 새 요청이 이 호출을 취소할 수 있게 한다.
            CompletableFuture<HttpResponse<java.io.InputStream>> pending =
                    httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());
            if (!job.attachPending(pending)) {
                emitter.complete();
                return;
            }
            HttpResponse<java.io.InputStream> response;
            try {
                response = pending.get();
            } catch (CancellationException e) {
                // 헤더를 기다리는 사이 같은 챕터의 새 요청에 밀려나 취소된 경우.
                emitter.complete();
                return;
            } catch (ExecutionException e) {
                throw e.getCause() instanceof Exception cause ? cause : e;
            }
            if (!job.attach(response.body())) {
                // 응답을 기다리는 사이 같은 챕터에 새 요청이 와서 이미 밀려난 경우.
                emitter.complete();
                return;
            }

            if (response.statusCode() != 200) {
                sendError(emitter, "AI_API_UNAVAILABLE", "AI API 응답 오류: " + response.statusCode());
                emitter.complete();
                return;
            }

            relaySse(emitter, response, novelId, chapterId, job);
        } catch (Exception e) {
            sendError(emitter, "AI_API_UNAVAILABLE", "번역 중 오류가 발생했습니다: " + e.getMessage());
            try {
                emitter.completeWithError(e);
            } catch (IllegalStateException ignored) {
                // 프론트 연결이 이미 끊겨 emitter가 onError 콜백으로 먼저 완료 처리된 경우 -
                // 중복 완료 호출이라 무시해도 안전하다(정상 완료 후 completeWithError가 다시
                // 불리는 문제를 막은 troubleshooting 17/20과 같은 종류의 방어).
            }
        }
    }

    /**
     * 번역 스트림은 긴 챕터일수록 정상적으로 몇 분씩 걸릴 수 있어 전체 응답 시간에 상한을 걸 수 없다.
     * 대신 "마지막으로 데이터를 받은 이후 얼마나 지났는지"를 워치독으로 감시하다가, idleTimeout을
     * 넘기면 응답 스트림을 강제로 닫아 readLine()을 깨우고 TRANSLATE_TIMEOUT 에러로 마무리한다.
     */
    private void relaySse(SseEmitter emitter, HttpResponse<java.io.InputStream> response, UUID novelId, UUID chapterId,
            ActiveTranslation job) throws IOException {
        AtomicLong lastActivityNanos = new AtomicLong(System.nanoTime());
        AtomicBoolean timedOut = new AtomicBoolean(false);
        // 클라이언트가 "중지"를 누르거나 idle 타임아웃/네트워크 오류로 스트림이 done 이벤트 없이 끊겨도,
        // 그때까지 도착한 줄들을 그대로 저장한다 - 다음에 이 챕터로 돌아왔을 때 처음부터 다시 요청하는 대신
        // 중단된 지점까지의 번역이 그대로 보이게 하기 위함.
        List<String> translatedLines = new ArrayList<>();

        // 프론트가 "정지"를 누르거나 연결이 끊기면 서블릿 컨테이너가 이 콜백들을 호출한다 - AI API
        // 응답 스트림을 즉시 닫아서 reader.readLine()에서 블로킹 중이던 릴레이 스레드를 바로 깨운다.
        // 이 콜백이 없으면 AI API가 다음 SSE 이벤트를 보낼 때까지(느린 모델이거나 청크 하나를
        // 여러 번 재시도 중이면 수십 초) 연결 끊김을 전혀 눈치채지 못해 "정지"가 한참 뒤에야
        // 반영되는 것처럼 보인다 - 특히 gemini-3.1-flash-lite처럼 미번역 재시도가 잦은 모델에서 심함.
        emitter.onCompletion(() -> closeQuietly(response.body()));
        emitter.onTimeout(() -> closeQuietly(response.body()));
        emitter.onError(ex -> closeQuietly(response.body()));

        ScheduledFuture<?> watchdog = watchdogScheduler.scheduleWithFixedDelay(() -> {
            if (System.nanoTime() - lastActivityNanos.get() > IDLE_TIMEOUT.toNanos()) {
                timedOut.set(true);
                closeQuietly(response.body());
                return;
            }
            // 단일 스레드 스케줄러가 느린 클라이언트 쓰기에 묶이지 않도록 전송은 가상 스레드에서 한다.
            executor.submit(() -> {
                try {
                    emitter.send(SseEmitter.event().comment("ping"));
                } catch (IOException | IllegalStateException e) {
                    // 브라우저가 떠남 - AI API 응답을 닫아 readLine()을 깨우고 Gemini 호출까지 중단시킨다.
                    closeQuietly(response.body());
                }
            });
        }, HEARTBEAT_SECONDS, HEARTBEAT_SECONDS, TimeUnit.SECONDS);

        // BufferedReader를 try-with-resources로 감싸면 done/error 분기의 return이 암묵적으로
        // reader.close()를 트리거하는데, 이때 발생하는 IOException(예: 원격이 이미 커넥션을 정리해
        // close 도중 broken pipe성 예외가 나는 경우)이 아래 catch로 잡혀 "번역은 이미 성공했는데도"
        // completeWithError가 다시 호출되는 문제가 있었다(응답이 이미 커밋된 뒤라 Spring이 "Cannot
        // render error page ... response has already been committed"만 로그에 남기고 프론트에는
        // network error로 보임). close()는 항상 별도로, 예외를 삼키며 수행한다.
        BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
        try {
            String eventName = null;
            StringBuilder dataBuffer = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                lastActivityNanos.set(System.nanoTime());
                if (line.startsWith("event:")) {
                    eventName = line.substring(6).trim();
                } else if (line.startsWith("data:")) {
                    dataBuffer.append(line.substring(5).trim());
                } else if (line.isEmpty() && eventName != null && !dataBuffer.isEmpty()) {
                    String dataJson = dataBuffer.toString();
                    emitter.send(SseEmitter.event().name(eventName).data(dataJson, MediaType.APPLICATION_JSON));

                    if ("line".equals(eventName)) {
                        collectLine(translatedLines, dataJson);
                    } else if ("title".equals(eventName)) {
                        if (!job.isSuperseded()) {
                            saveTranslatedTitle(novelId, chapterId, dataJson);
                        }
                    } else if ("done".equals(eventName)) {
                        if (!job.isSuperseded()) {
                            persistTranslation(novelId, chapterId, dataJson);
                        }
                        emitter.complete();
                        return;
                    } else if ("error".equals(eventName)) {
                        persistPartialTranslation(novelId, chapterId, translatedLines, job);
                        emitter.complete();
                        return;
                    }
                    eventName = null;
                    dataBuffer.setLength(0);
                }
            }
        } catch (IOException e) {
            persistPartialTranslation(novelId, chapterId, translatedLines, job);
            if (job.isSuperseded()) {
                // 같은 챕터의 새 요청에 밀려난 경우 - 오류가 아니라 정상적인 교체라 조용히 끝낸다.
                emitter.complete();
                return;
            }
            if (timedOut.get()) {
                sendError(emitter, "TRANSLATE_TIMEOUT", "번역 응답이 지연되어 중단되었습니다. 잠시 후 다시 시도해주세요.");
                emitter.complete();
                return;
            }
            throw e;
        } finally {
            watchdog.cancel(true);
            try {
                reader.close();
            } catch (IOException ignored) {
            }
        }
        persistPartialTranslation(novelId, chapterId, translatedLines, job);
        emitter.complete();
    }

    private void collectLine(List<String> translatedLines, String lineDataJson) {
        try {
            JsonNode node = objectMapper.readTree(lineDataJson);
            int index = node.path("index").asInt(translatedLines.size());
            String text = node.path("text").asText("");
            while (translatedLines.size() <= index) {
                translatedLines.add("");
            }
            translatedLines.set(index, text);
        } catch (Exception ignored) {
            // 파싱 실패한 줄 하나 때문에 스트림 전체를 실패시키지 않는다.
        }
    }

    private void persistPartialTranslation(
            UUID novelId, UUID chapterId, List<String> translatedLines, ActiveTranslation job) {
        if (translatedLines.isEmpty() || job.isSuperseded()) {
            return;
        }
        saveTranslatedText(novelId, chapterId, String.join("\n", translatedLines));
    }

    private void persistTranslation(UUID novelId, UUID chapterId, String doneDataJson) {
        try {
            JsonNode node = objectMapper.readTree(doneDataJson);
            saveTranslatedText(novelId, chapterId, node.path("translatedText").asText(""));
        } catch (Exception ignored) {
            // done 이벤트 파싱/저장 실패는 스트림 자체의 성공 여부와 무관하므로 조용히 무시한다.
        }
    }

    private void saveTranslatedTitle(UUID novelId, UUID chapterId, String titleDataJson) {
        try {
            String title = objectMapper.readTree(titleDataJson).path("text").asText("");
            chapterRepository.findByIdAndNovelId(chapterId, novelId).ifPresent(chapter -> {
                chapter.setTranslatedTitle(title);
                chapterRepository.save(chapter);
            });
        } catch (Exception ignored) {
            // 제목 저장 실패 때문에 본문 번역 스트림을 실패시키지 않는다.
        }
    }

    private void saveTranslatedText(UUID novelId, UUID chapterId, String translatedText) {
        chapterRepository.findByIdAndNovelId(chapterId, novelId).ifPresent(chapter -> {
            chapter.setTranslatedText(translatedText);
            chapter.setUpdatedAt(OffsetDateTime.now());
            chapterRepository.save(chapter);
        });
    }

    private void closeQuietly(Closeable closeable) {
        try {
            closeable.close();
        } catch (IOException ignored) {
        }
    }

    private void sendError(SseEmitter emitter, String code, String message) {
        try {
            emitter.send(SseEmitter.event().name("error").data(Map.of("code", code, "message", message),
                    MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException ignored) {
            // IllegalStateException: 프론트 연결 끊김으로 emitter가 onError 콜백을 통해 이미
            // 완료 처리된 뒤 호출된 경우 - send() 자체가 무의미하므로 조용히 무시한다.
        }
    }

    /** 챕터 하나에 대해 진행 중인 번역 - 새 요청에 밀려나면(supersede) AI API 응답을 닫아 즉시 중단시킨다. */
    private static final class ActiveTranslation {
        private final AtomicBoolean superseded = new AtomicBoolean(false);
        private volatile Closeable upstream;
        private volatile CompletableFuture<?> pendingRequest;

        void supersede() {
            superseded.set(true);
            CompletableFuture<?> pending = pendingRequest;
            if (pending != null) {
                pending.cancel(true);
            }
            Closeable current = upstream;
            if (current != null) {
                try {
                    current.close();
                } catch (IOException ignored) {
                }
            }
        }

        /** 응답 헤더를 기다리는 요청을 연결한다. 이미 밀려난 상태면 바로 취소하고 false를 반환한다. */
        boolean attachPending(CompletableFuture<?> pending) {
            pendingRequest = pending;
            if (superseded.get()) {
                pending.cancel(true);
                return false;
            }
            return true;
        }

        /** AI API 응답 스트림을 연결한다. 이미 밀려난 상태면 바로 닫고 false를 반환한다. */
        boolean attach(Closeable body) {
            upstream = body;
            if (superseded.get()) {
                try {
                    body.close();
                } catch (IOException ignored) {
                }
                return false;
            }
            return true;
        }

        boolean isSuperseded() {
            return superseded.get();
        }
    }
}
