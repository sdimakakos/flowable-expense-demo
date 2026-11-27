package com.example.expense;

/** Stored as the constant name in expense.status; must match ck_expense_status. */
public enum ExpenseStatus {
    SUBMITTED,   // waiting for a decision (or about to be auto-approved)
    APPROVED,
    REJECTED
}
