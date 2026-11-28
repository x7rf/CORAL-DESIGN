package coral.repair;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.google.genai.Client;
import com.google.genai.errors.ApiException;
import com.google.genai.types.Content;
import com.google.genai.types.GenerateContentConfig;
import com.google.genai.types.GenerateContentResponse;
import com.google.genai.types.HttpOptions;
import com.google.genai.types.HttpRetryOptions;
import com.google.genai.types.Part;

import coral.worker.StageFailure;

/**
 * The one place CORAL talks to Google Gemini, through the Google Gen AI Java SDK. The key and model come from the
 * environment (GEMINI_API_KEY, GEMINI_MODEL), which Compose gives to the coral container only; they are never logged.
 * Answers are requested as JSON matching a schema. Busy or rate-limited replies are retried with back-off by the SDK,
 * all within the stage's time limit (D-02).
 */
@Component
@ConditionalOnProperty(name = "coral.repair.model", havingValue = "gemini", matchIfMissing = true)
public class GeminiClient implements RepairModel {

    private static final Logger log = LoggerFactory.getLogger(GeminiClient.class);
    /** "High demand" (503), rate limits (429) and other transient errors: up to 5 tries, 2 s to 30 s apart. */
    private static final HttpRetryOptions RETRIES = HttpRetryOptions.builder()
            .attempts(5).initialDelay(2.0).maxDelay(30.0).httpStatusCodes(429, 500, 503, 504).build();

    private final String apiKey;
    private final String model;
    private volatile Client client;

    public GeminiClient(@Value("${GEMINI_API_KEY:}") String apiKey, @Value("${GEMINI_MODEL:}") String model) {
        this.apiKey = apiKey.strip();
        this.model = model.strip();
        if (configured()) {
            log.info("Gemini: model {}, API key set", this.model);
        } else {
            log.warn("Gemini is not configured (GEMINI_API_KEY or GEMINI_MODEL is empty): detected cycles wait for it");
        }
    }

    @Override
    public boolean configured() {
        return !apiKey.isEmpty() && !model.isEmpty();
    }

    @Override
    public String name() {
        return model;
    }

    @Override
    public String generateJson(String instructions, String request, Map<String, Object> schema, Duration timeLimit) {
        if (!configured()) {
            throw new StageFailure("Gemini is not configured");
        }
        if (timeLimit.isZero()) {
            throw new StageFailure("no stage time left for a Gemini request");
        }
        GenerateContentConfig config = GenerateContentConfig.builder()
                .systemInstruction(Content.fromParts(Part.fromText(instructions)))
                .responseMimeType("application/json")
                .responseJsonSchema(schema)
                .temperature(0.2f)
                .httpOptions(HttpOptions.builder().retryOptions(RETRIES)
                        .timeout((int) Math.min(timeLimit.toMillis(), Integer.MAX_VALUE)))
                .build();
        CompletableFuture<GenerateContentResponse> call =
                CompletableFuture.supplyAsync(() -> client().models.generateContent(model, request, config));
        try {
            GenerateContentResponse response = call.get(timeLimit.toMillis(), TimeUnit.MILLISECONDS);
            String text = response.text();
            if (text == null || text.isBlank()) {
                throw new StageFailure("Gemini returned no text (finish reason " + response.finishReason() + ")");
            }
            return text;
        } catch (TimeoutException e) {
            call.cancel(true);
            throw new StageFailure("stage time limit reached while waiting for Gemini");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StageFailure("interrupted while waiting for Gemini");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof ApiException api) {
                throw new StageFailure("Gemini error " + api.code() + " " + api.status() + ": " + api.message());
            }
            throw new StageFailure("Gemini request failed: " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
        }
    }

    private Client client() {
        if (client == null) {
            synchronized (this) {
                if (client == null) {
                    client = Client.builder().apiKey(apiKey)
                            .httpOptions(HttpOptions.builder().retryOptions(RETRIES).build()).build();
                }
            }
        }
        return client;
    }
}
