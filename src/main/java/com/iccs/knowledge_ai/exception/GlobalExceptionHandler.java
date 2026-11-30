package com.iccs.knowledge_ai.exception;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<?> handleValidation(
            MethodArgumentNotValidException ex) {

        var error = ex.getBindingResult().getFieldError();

        String message = error == null
                ? "Invalid request"
                : error.getDefaultMessage();

        return ResponseEntity.badRequest().body(
                Map.of(
                        "success", false,
                        "message", message
                )
        );
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<?> handleStatus(
            ResponseStatusException ex) {

        return ResponseEntity.status(ex.getStatusCode())
                .body(Map.of(
                        "success", false,
                        "message", ex.getReason() == null
                                ? "Request failed"
                                : ex.getReason()
                ));
    }

    @ExceptionHandler(RestClientResponseException.class)
    public ResponseEntity<?> handleGroqError(
            RestClientResponseException ex) {
                System.err.println(
                    "Groq HTTP Status: " + ex.getStatusCode()
            );

        if (ex.getStatusCode().value() == 429) {
            return ResponseEntity
                    .status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of(
                            "success", false,
                            "message",
                            "AI rate limit exceeded. Try again later."
                    ));
        }

        return ResponseEntity
                .status(HttpStatus.BAD_GATEWAY)
                .body(Map.of(
                        "success", false,
                        "message",
                        "AI provider request failed"
                ));
    }

    @ExceptionHandler(ResourceAccessException.class)
    public ResponseEntity<?> handleConnectionError(
            ResourceAccessException ex) {

        return ResponseEntity
                .status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of(
                        "success", false,
                        "message",
                        "AI provider is unreachable or timed out"
                ));
    }
}