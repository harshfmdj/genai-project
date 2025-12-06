package com.project;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public class GenerateTextFromTextInput {
    public static void main(String[] args) {
        // Reuse your existing env var
        String apiKey = System.getenv("GOOGLE_AI_API_KEY");

        if (apiKey == null || apiKey.isEmpty()) {
            System.err.println("Error: GOOGLE_AI_API_KEY environment variable not set");
            System.err.println("Get your API key from: https://aistudio.google.com/app/apikey");
            System.err.println("Then set it with: export GOOGLE_AI_API_KEY='your-api-key'");
            System.exit(1);
        }

        try {
            // 1) Build Gemini client config
            GeminiApiClient.Config config = new GeminiApiClient.Config(apiKey)
                    .modelName("gemini-2.5-flash")      // optional
                    .maxRetries(3)                      // optional
                    .timeout(java.time.Duration.ofSeconds(30)) // optional
                    .maxOutputTokens(8192);             // optional

            // 2) Create client
            GeminiApiClient client = new GeminiApiClient(config);

            // 3) Call generateContent
            String prompt = "Write a detailed 1000-word essay explaining how AI works";

            GeminiApiClient.GenerateContentResponse response =
                    client.generateContent(prompt);

            // 4) Print result + some metrics
            System.out.println("=== RESPONSE TEXT ===");
            System.out.println(response.getText());
            System.out.println();
            System.out.println("Truncated: " + response.isTruncated());
            System.out.println("Token count: " + response.getTokenCount());
            System.out.println("Total requests: " + client.getTotalRequests());
            System.out.println("Successful: " + client.getSuccessfulRequests());
            System.out.println("Failed: " + client.getFailedRequests());

        } catch (GeminiApiClient.GeminiApiException e) {
            System.err.println("Gemini API error: " + e.getMessage());
            e.printStackTrace();
        }
    }
}