package com.project;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public class GenerateTextFromTextInput {
    public static void main(String[] args) {
        String apiKey = System.getenv("GOOGLE_AI_API_KEY");

        if (apiKey == null || apiKey.isEmpty()) {
            System.err.println("Error: GOOGLE_AI_API_KEY environment variable not set");
            System.err.println("Get your API key from: https://aistudio.google.com/app/apikey");
            System.err.println("Then set it with: export GOOGLE_AI_API_KEY='your-api-key'");
            System.exit(1);
        }

        try {
            String prompt = "Write a detailed 1000-word essay explaining how AI works";
            String response = generateContent(apiKey, prompt);
            System.out.println("Response: " + response);
        } catch (Exception e) {
            System.err.println("Error: " + e.getMessage());
            e.printStackTrace();
        }
    }

    private static String generateContent(String apiKey, String prompt) throws Exception {
        // Use Gemini 2.5 Flash - confirmed working on free tier
        String urlString = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=" + apiKey;

        int maxRetries = 3;
        int retryDelaySeconds = 60;

        for (int attempt = 1; attempt <= maxRetries; attempt++) {
            try {
                return makeRequest(urlString, prompt);
            } catch (Exception e) {
                if (e.getMessage().contains("429") && attempt < maxRetries) {
                    System.out.println("Rate limit hit. Waiting " + retryDelaySeconds + " seconds before retry " + attempt + "...");
                    Thread.sleep(retryDelaySeconds * 1000);
                } else {
                    throw e;
                }
            }
        }
        throw new Exception("Failed after " + maxRetries + " attempts");
    }

    private static String makeRequest(String urlString, String prompt) throws Exception {
        URL url = new URL(urlString);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();

        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setDoOutput(true);

        // Create JSON request body with higher token limit
        // 8192 tokens = approximately 5,000-6,500 words
        String jsonRequest = String.format(
                "{\"contents\":[{\"parts\":[{\"text\":\"%s\"}]}],\"generationConfig\":{\"maxOutputTokens\":8192}}",
                escapeJson(prompt)
        );

        // Send request
        try (OutputStream os = conn.getOutputStream()) {
            byte[] input = jsonRequest.getBytes(StandardCharsets.UTF_8);
            os.write(input, 0, input.length);
        }

        // Read response
        int responseCode = conn.getResponseCode();

        if (responseCode == HttpURLConnection.HTTP_OK) {
            String responseText = readStream(conn.getInputStream());
            return extractText(responseText);
        } else {
            String errorText = readStream(conn.getErrorStream());
            throw new Exception("HTTP error code: " + responseCode + ", Response: " + errorText);
        }
    }

    private static String readStream(java.io.InputStream stream) throws Exception {
        BufferedReader in = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
        StringBuilder response = new StringBuilder();
        String inputLine;

        while ((inputLine = in.readLine()) != null) {
            response.append(inputLine);
        }
        in.close();

        return response.toString();
    }

    private static String extractText(String jsonResponse) {
        // Check if response was truncated
        if (jsonResponse.contains("\"finishReason\"")) {
            int reasonIndex = jsonResponse.indexOf("\"finishReason\"");
            int reasonStart = jsonResponse.indexOf("\"", reasonIndex + 15);
            int reasonEnd = jsonResponse.indexOf("\"", reasonStart + 1);
            if (reasonStart != -1 && reasonEnd != -1) {
                String finishReason = jsonResponse.substring(reasonStart + 1, reasonEnd);
                if ("MAX_TOKENS".equals(finishReason) || "LENGTH".equals(finishReason)) {
                    System.err.println("\n⚠️  WARNING: Response was truncated due to token limit!");
                    System.err.println("The model reached maximum generation length.");
                    System.err.println("Consider asking for a shorter response or breaking into parts.\n");
                }
            }
        }

        // Simple string parsing to extract text (no JSON library needed)
        // Find the first "text" field in the response
        int textIndex = jsonResponse.indexOf("\"text\"");
        if (textIndex == -1) {
            return "Could not parse response";
        }

        int startQuote = jsonResponse.indexOf("\"", textIndex + 7);
        int endQuote = jsonResponse.indexOf("\"", startQuote + 1);

        if (startQuote == -1 || endQuote == -1) {
            return "Could not parse response";
        }

        return unescapeJson(jsonResponse.substring(startQuote + 1, endQuote));
    }

    private static String escapeJson(String text) {
        return text.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    private static String unescapeJson(String text) {
        return text.replace("\\n", "\n")
                .replace("\\r", "\r")
                .replace("\\t", "\t")
                .replace("\\\"", "\"")
                .replace("\\\\", "\\");
    }
}