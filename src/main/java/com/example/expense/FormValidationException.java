package com.example.expense;

import java.util.List;

/** A form submission or a form design that doesn't pass the server's checks. Answered with 400 and the list. */
public class FormValidationException extends RuntimeException {

    private final List<String> errors;

    public FormValidationException(String message, List<String> errors) {
        super(message + ": " + String.join("; ", errors));
        this.errors = List.copyOf(errors);
    }

    public List<String> errors() {
        return errors;
    }
}
