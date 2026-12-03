package com.example.expense;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Form checks answer 400 with what is wrong, so the page can show it:
 *   {"status": 400, "message": "form not valid: Comment: Please give a reason for rejecting", "errors": ["..."]}
 * (Spring Boot leaves the message out of its default error body.)
 */
@RestControllerAdvice
public class ApiErrors {

    @ExceptionHandler(FormValidationException.class)
    ResponseEntity<Map<String, Object>> formNotValid(FormValidationException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", 400);
        body.put("message", e.getMessage());
        body.put("errors", e.errors());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
    }

    /** Process models from the modeller: {"status": 400, "message": "...", "problems": [{"elementId", "message"}]} */
    @ExceptionHandler(ModelValidationException.class)
    ResponseEntity<Map<String, Object>> modelNotValid(ModelValidationException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", 400);
        body.put("message", e.getMessage());
        body.put("problems", e.problems());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
    }
}
