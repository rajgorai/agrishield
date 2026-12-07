package com.agrishield.backend.controller;

import com.agrishield.backend.entity.ChatHistory;
import com.agrishield.backend.model.User;
import com.agrishield.backend.repository.ChatHistoryRepository;
import com.agrishield.backend.repository.UserRepository;
import com.agrishield.backend.security.JwtUtil;
import com.agrishield.backend.service.GeminiService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final GeminiService geminiService;
    private final ChatHistoryRepository chatHistoryRepository;
    private final UserRepository userRepository;
    private final JwtUtil jwtUtil;

    public ChatController(GeminiService geminiService,
                          ChatHistoryRepository chatHistoryRepository,
                          UserRepository userRepository,
                          JwtUtil jwtUtil) {
        this.geminiService = geminiService;
        this.chatHistoryRepository = chatHistoryRepository;
        this.userRepository = userRepository;
        this.jwtUtil = jwtUtil;
    }

    // ===== Helper method to build Context-Aware Prompt =====
    private String buildContextPrompt(String question, User user) {
        LocalDateTime now = LocalDateTime.now();
        DateTimeFormatter dateFormatter = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy");
        DateTimeFormatter timeFormatter = DateTimeFormatter.ofPattern("HH:mm");

        String currentDate = now.format(dateFormatter);
        String currentTime = now.format(timeFormatter);

        // Get district, fallback to West Bengal if null
        String region = (user != null && user.getDistrict() != null && !user.getDistrict().isEmpty())
                ? user.getDistrict() + ", India"
                : "West Bengal, India";

        // We wrap the user's question with invisible system instructions
        return "System Note: The current date is " + currentDate + ", time is " + currentTime +
                ". The user is located in " + region +
                ". Keep the current season, local weather patterns, and Indian agricultural cycles (Kharif, Rabi, Zaid) in mind when answering. " +
                "User Question: " + question;
    }

    // ===== POST: /api/chat/ask (Text only, with conversation history) =====
    @PostMapping("/ask")
    public ResponseEntity<?> askQuestion(
            @RequestBody Map<String, Object> payload,
            HttpServletRequest request) {

        try {
            String question = (String) payload.get("question");
            if (question == null || question.trim().isEmpty()) {
                return ResponseEntity.badRequest().body(Map.of("error", "Question is required"));
            }

            // Extract history (list of {role, text})
            List<Map<String, String>> history = new ArrayList<>();
            Object historyObj = payload.get("history");
            if (historyObj instanceof List) {
                for (Object item : (List<?>) historyObj) {
                    if (item instanceof Map) {
                        Map<?, ?> m = (Map<?, ?>) item;
                        String role = m.get("role") != null ? m.get("role").toString() : "user";
                        String text = m.get("text") != null ? m.get("text").toString() : "";
                        Map<String, String> entry = new HashMap<>();
                        entry.put("role", role);
                        entry.put("text", text);
                        history.add(entry);
                    }
                }
            }

            // 1. Get User BEFORE calling Gemini so we know their region
            User user = null;
            String authHeader = request.getHeader("Authorization");
            if (authHeader != null && authHeader.startsWith("Bearer ")) {
                try {
                    String token = authHeader.substring(7);
                    String phone = jwtUtil.extractPhone(token);
                    user = userRepository.findByPhone(phone).orElse(null);
                } catch (Exception e) {
                    // Ignore invalid token for context
                }
            }

            // 2. Build context-aware prompt and call Gemini
            String contextPrompt = buildContextPrompt(question, user);
            String answer = geminiService.askQuestion(contextPrompt, history);

            // 3. Save chat history (using the original question, not the system prompt)
            if (user != null) {
                ChatHistory chat = new ChatHistory();
                chat.setUserId(user.getId());
                chat.setQuestion(question);
                chat.setAnswer(answer);
                chatHistoryRepository.save(chat);
            }

            return ResponseEntity.ok(Map.of("answer", answer));
        } catch (Exception e) {
            System.out.println("❌ [Chat] " + e.getMessage());
            return ResponseEntity.status(500).body(Map.of("error", e.getMessage()));
        }
    }

    // ===== POST: /api/chat/ask-with-image (Gemini Vision) =====
    @PostMapping("/ask-with-image")
    public ResponseEntity<?> askWithImage(
            @RequestParam("image") MultipartFile image,
            @RequestParam(value = "question", defaultValue = "") String question,
            HttpServletRequest request) {
        try {
            // 1. Get User BEFORE calling Gemini
            User user = null;
            String authHeader = request.getHeader("Authorization");
            if (authHeader != null && authHeader.startsWith("Bearer ")) {
                try {
                    String token = authHeader.substring(7);
                    String phone = jwtUtil.extractPhone(token);
                    user = userRepository.findByPhone(phone).orElse(null);
                } catch (Exception e) {}
            }

            // 2. Build context-aware prompt
            String finalQuestion = (question == null || question.trim().isEmpty())
                    ? "Please analyze this crop leaf image and provide a treatment plan."
                    : question;
            String contextPrompt = buildContextPrompt(finalQuestion, user);

            // 3. Call Gemini Vision with the context prompt
            String answer = geminiService.askWithImage(
                    contextPrompt,
                    image.getBytes(),
                    image.getContentType()
            );

            // 4. Save chat history
            if (user != null) {
                ChatHistory chat = new ChatHistory();
                chat.setUserId(user.getId());
                chat.setQuestion(question.isEmpty() ? "[Image analysis]" : question + " [with image]");
                chat.setAnswer(answer);
                chatHistoryRepository.save(chat);
            }

            return ResponseEntity.ok(Map.of("answer", answer));
        } catch (Exception e) {
            System.out.println("❌ [ChatController] askWithImage failed: " + e.getMessage());
            return ResponseEntity.status(500).body(Map.of("error", e.getMessage()));
        }
    }

    // ===== GET: /api/chat/history (With Pagination) =====
    @GetMapping("/history")
    public ResponseEntity<?> getHistory(
            HttpServletRequest request,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {

        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return ResponseEntity.status(401).body("Missing or invalid token");
        }

        try {
            String token = authHeader.substring(7);
            String phone = jwtUtil.extractPhone(token);
            User user = userRepository.findByPhone(phone)
                    .orElseThrow(() -> new RuntimeException("User not found"));

            Pageable pageable = PageRequest.of(page, size, Sort.by("createdAt").descending());
            Page<ChatHistory> historyPage = chatHistoryRepository.findByUserIdOrderByCreatedAtDesc(user.getId(), pageable);

            return ResponseEntity.ok(historyPage);
        } catch (Exception e) {
            return ResponseEntity.status(500).body("Error fetching history: " + e.getMessage());
        }
    }
}