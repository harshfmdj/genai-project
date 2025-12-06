package com.project;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Production-grade client for Google Gemini API
 * Features: Proper error handling, retry logic, timeouts, logging, JSON parsing
 */
public class GeminiApiClient {
    
    private static final Logger logger = LoggerFactory.getLogger(GeminiApiClient.class);
    private static final ObjectMapper objectMapper = new ObjectMapper();
    
    // Configuration
    private final String apiKey;
    private final String modelName;
    private final int maxRetries;
    private final Duration timeout;
    private final int maxOutputTokens;
    
    // Metrics
    private int totalRequests = 0;
    private int successfulRequests = 0;
    private int failedRequests = 0;
    
    public GeminiApiClient(Config config) {
        this.apiKey = validateApiKey(config.getApiKey());
        this.modelName = config.getModelName();
        this.maxRetries = config.getMaxRetries();
        this.timeout = config.getTimeout();
        this.maxOutputTokens = config.getMaxOutputTokens();
        
        logger.info("GeminiApiClient initialized with model: {}", modelName);
    }
    
    /**
     * Generate content from text prompt
     */
    public GenerateContentResponse generateContent(String prompt) throws GeminiApiException {
        if (prompt == null || prompt.trim().isEmpty()) {
            throw new IllegalArgumentException("Prompt cannot be null or empty");
        }
        
        totalRequests++;
        logger.debug("Generating content for prompt (length: {})", prompt.length());
        
        for (int attempt = 1; attempt <= maxRetries; attempt++) {
            try {
                return executeRequest(prompt, attempt);
            } catch (RateLimitException e) {
                if (attempt < maxRetries) {
                    long waitTime = calculateBackoff(attempt);
                    logger.warn("Rate limit hit on attempt {}/{}. Waiting {} seconds...", 
                               attempt, maxRetries, waitTime);
                    sleep(waitTime);
                } else {
                    failedRequests++;
                    throw e;
                }
            } catch (GeminiApiException e) {
                if (attempt < maxRetries && isRetryable(e)) {
                    long waitTime = calculateBackoff(attempt);
                    logger.warn("Retryable error on attempt {}/{}. Waiting {} seconds: {}", 
                               attempt, maxRetries, waitTime, e.getMessage());
                    sleep(waitTime);
                } else {
                    failedRequests++;
                    throw e;
                }
            }
        }
        
        failedRequests++;
        throw new GeminiApiException("Failed after " + maxRetries + " attempts");
    }
    
    private GenerateContentResponse executeRequest(String prompt, int attempt) 
            throws GeminiApiException {
        
        HttpURLConnection conn = null;
        long startTime = System.currentTimeMillis();
        
        try {
            String urlString = String.format(
                "https://generativelanguage.googleapis.com/v1beta/models/%s:generateContent?key=%s",
                modelName, apiKey
            );
            
            URL url = new URL(urlString);
            conn = (HttpURLConnection) url.openConnection();
            
            // Set timeouts
            conn.setConnectTimeout((int) timeout.toMillis());
            conn.setReadTimeout((int) timeout.toMillis());
            
            // Set headers
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("User-Agent", "GeminiApiClient/1.0");
            conn.setDoOutput(true);
            
            // Create request body
            String requestBody = createRequestBody(prompt);
            
            // Send request
            try (OutputStream os = conn.getOutputStream()) {
                byte[] input = requestBody.getBytes(StandardCharsets.UTF_8);
                os.write(input);
            }
            
            // Read response
            int responseCode = conn.getResponseCode();
            long responseTime = System.currentTimeMillis() - startTime;
            
            if (responseCode == HttpURLConnection.HTTP_OK) {
                String responseBody = readStream(conn.getInputStream());
                GenerateContentResponse response = parseResponse(responseBody);
                
                successfulRequests++;
                logger.info("Request successful (attempt: {}, time: {}ms, tokens: {})", 
                           attempt, responseTime, response.getTokenCount());
                
                return response;
                
            } else if (responseCode == 429) {
                String errorBody = readStream(conn.getErrorStream());
                logger.warn("Rate limit exceeded (429): {}", errorBody);
                throw new RateLimitException("Rate limit exceeded", responseCode, errorBody);
                
            } else if (responseCode >= 500) {
                String errorBody = readStream(conn.getErrorStream());
                logger.error("Server error ({}): {}", responseCode, errorBody);
                throw new ServerException("Server error", responseCode, errorBody);
                
            } else {
                String errorBody = readStream(conn.getErrorStream());
                logger.error("Client error ({}): {}", responseCode, errorBody);
                throw new ClientException("Client error", responseCode, errorBody);
            }
            
        } catch (IOException e) {
            logger.error("Network error on attempt {}: {}", attempt, e.getMessage());
            throw new GeminiApiException("Network error: " + e.getMessage(), e);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
    
    private String createRequestBody(String prompt) throws GeminiApiException {
        try {
            return String.format(
                "{\"contents\":[{\"parts\":[{\"text\":%s}]}],\"generationConfig\":{\"maxOutputTokens\":%d}}",
                objectMapper.writeValueAsString(prompt),
                maxOutputTokens
            );
        } catch (Exception e) {
            throw new GeminiApiException("Failed to create request body", e);
        }
    }
    
    private GenerateContentResponse parseResponse(String responseBody) throws GeminiApiException {
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode candidates = root.get("candidates");
            
            if (candidates == null || candidates.isEmpty()) {
                throw new GeminiApiException("No candidates in response");
            }
            
            JsonNode firstCandidate = candidates.get(0);
            JsonNode content = firstCandidate.get("content");
            JsonNode parts = content.get("parts");
            String text = parts.get(0).get("text").asText();
            
            // Check if truncated
            String finishReason = firstCandidate.get("finishReason").asText();
            boolean truncated = "MAX_TOKENS".equals(finishReason) || "LENGTH".equals(finishReason);
            
            // Extract token usage if available
            int tokenCount = 0;
            if (root.has("usageMetadata")) {
                JsonNode usage = root.get("usageMetadata");
                tokenCount = usage.get("totalTokenCount").asInt();
            }
            
            return new GenerateContentResponse(text, truncated, tokenCount);
            
        } catch (Exception e) {
            throw new GeminiApiException("Failed to parse response", e);
        }
    }
    
    private String readStream(java.io.InputStream stream) throws IOException {
        if (stream == null) return "";
        
        StringBuilder response = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                response.append(line);
            }
        }
        return response.toString();
    }
    
    private String validateApiKey(String apiKey) {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            throw new IllegalArgumentException("API key cannot be null or empty");
        }
        if (!apiKey.startsWith("AIza")) {
            logger.warn("API key format looks incorrect (should start with 'AIza')");
        }
        return apiKey;
    }
    
    private boolean isRetryable(GeminiApiException e) {
        return e instanceof ServerException || e instanceof RateLimitException;
    }
    
    private long calculateBackoff(int attempt) {
        // Exponential backoff: 2^attempt seconds
        return (long) Math.pow(2, attempt);
    }
    
    private void sleep(long seconds) {
        try {
            TimeUnit.SECONDS.sleep(seconds);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            logger.warn("Sleep interrupted", e);
        }
    }
    
    // Getters for metrics
    public int getTotalRequests() { return totalRequests; }
    public int getSuccessfulRequests() { return successfulRequests; }
    public int getFailedRequests() { return failedRequests; }
    
    // Configuration class
    public static class Config {
        private String apiKey;
        private String modelName = "gemini-2.5-flash";
        private int maxRetries = 3;
        private Duration timeout = Duration.ofSeconds(30);
        private int maxOutputTokens = 8192;
        
        public Config(String apiKey) {
            this.apiKey = apiKey;
        }
        
        public Config modelName(String modelName) {
            this.modelName = modelName;
            return this;
        }
        
        public Config maxRetries(int maxRetries) {
            this.maxRetries = maxRetries;
            return this;
        }
        
        public Config timeout(Duration timeout) {
            this.timeout = timeout;
            return this;
        }
        
        public Config maxOutputTokens(int maxOutputTokens) {
            this.maxOutputTokens = maxOutputTokens;
            return this;
        }
        
        // Getters
        public String getApiKey() { return apiKey; }
        public String getModelName() { return modelName; }
        public int getMaxRetries() { return maxRetries; }
        public Duration getTimeout() { return timeout; }
        public int getMaxOutputTokens() { return maxOutputTokens; }
    }
    
    // Response class
    public static class GenerateContentResponse {
        private final String text;
        private final boolean truncated;
        private final int tokenCount;
        
        public GenerateContentResponse(String text, boolean truncated, int tokenCount) {
            this.text = text;
            this.truncated = truncated;
            this.tokenCount = tokenCount;
        }
        
        public String getText() { return text; }
        public boolean isTruncated() { return truncated; }
        public int getTokenCount() { return tokenCount; }
    }
    
    // Exception classes
    public static class GeminiApiException extends Exception {
        public GeminiApiException(String message) {
            super(message);
        }
        
        public GeminiApiException(String message, Throwable cause) {
            super(message, cause);
        }
    }
    
    public static class ClientException extends GeminiApiException {
        private final int statusCode;
        private final String responseBody;
        
        public ClientException(String message, int statusCode, String responseBody) {
            super(message + " (HTTP " + statusCode + ")");
            this.statusCode = statusCode;
            this.responseBody = responseBody;
        }
        
        public int getStatusCode() { return statusCode; }
        public String getResponseBody() { return responseBody; }
    }
    
    public static class ServerException extends GeminiApiException {
        private final int statusCode;
        private final String responseBody;
        
        public ServerException(String message, int statusCode, String responseBody) {
            super(message + " (HTTP " + statusCode + ")");
            this.statusCode = statusCode;
            this.responseBody = responseBody;
        }
        
        public int getStatusCode() { return statusCode; }
        public String getResponseBody() { return responseBody; }
    }
    
    public static class RateLimitException extends GeminiApiException {
        private final int statusCode;
        private final String responseBody;
        
        public RateLimitException(String message, int statusCode, String responseBody) {
            super(message + " (HTTP " + statusCode + ")");
            this.statusCode = statusCode;
            this.responseBody = responseBody;
        }
        
        public int getStatusCode() { return statusCode; }
        public String getResponseBody() { return responseBody; }
    }
}