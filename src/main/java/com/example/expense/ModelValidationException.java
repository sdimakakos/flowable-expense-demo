package com.example.expense;

import java.util.List;

/** A process model that doesn't pass ProcessModelValidator. Answered with 400 and the problems (ApiErrors). */
public class ModelValidationException extends RuntimeException {

    private final List<ProcessModelValidator.Problem> problems;

    public ModelValidationException(String message, List<ProcessModelValidator.Problem> problems) {
        super(message + ": " + String.join("; ", problems.stream().map(ProcessModelValidator.Problem::toString).toList()));
        this.problems = List.copyOf(problems);
    }

    public List<ProcessModelValidator.Problem> problems() {
        return problems;
    }
}
