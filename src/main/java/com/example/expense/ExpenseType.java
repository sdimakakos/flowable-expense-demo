package com.example.expense;

/**
 * Expense categories. Stored as the constant name (e.g. "TRAVEL") in expense.expense_type.
 * Display names and translations live in the React app, keyed by these codes.
 *
 * Adding a type: add a constant here AND a Flyway migration that replaces the
 * ck_expense_type check constraint (see V3__create_expense_table.sql), AND a label in frontend/src/i18n.jsx.
 * Never rename or remove a constant that existing rows use.
 */
public enum ExpenseType {
    TRAVEL,
    MEALS,
    ACCOMMODATION,
    EQUIPMENT,
    OTHER
}
