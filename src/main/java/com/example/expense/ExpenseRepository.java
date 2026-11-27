package com.example.expense;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

/**
 * Plain SQL access to the expense table (created by V3__create_expense_table.sql).
 * Runs in the caller's transaction, the same one Flowable uses.
 */
@Repository
public class ExpenseRepository {

    private static final String SELECT = """
            select id, process_instance_id, employee, expense_type, amount, description,
                   status, created_at, decided_at, decided_by
            from expense""";

    private static final RowMapper<Expense> MAPPER = (rs, i) -> new Expense(
            rs.getLong("id"),
            rs.getString("process_instance_id"),
            rs.getString("employee"),
            ExpenseType.valueOf(rs.getString("expense_type")),
            rs.getBigDecimal("amount"),
            rs.getString("description"),
            ExpenseStatus.valueOf(rs.getString("status")),
            toLocal(rs.getTimestamp("created_at")),
            toLocal(rs.getTimestamp("decided_at")),
            rs.getString("decided_by"));

    private final JdbcClient jdbc;

    public ExpenseRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Inserts a SUBMITTED expense and returns its generated id. */
    public long insert(String employee, ExpenseType type, BigDecimal amount, String description) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("""
                insert into expense (employee, expense_type, amount, description, status)
                values (:employee, :type, :amount, :description, :status)""")
            .param("employee", employee)
            .param("type", type.name())
            .param("amount", amount)
            .param("description", description)
            .param("status", ExpenseStatus.SUBMITTED.name())
            .update(key, "id");
        return key.getKeyAs(Number.class).longValue();
    }

    public void linkProcess(long id, String processInstanceId) {
        jdbc.sql("update expense set process_instance_id = :pi where id = :id")
            .param("pi", processInstanceId)
            .param("id", id)
            .update();
    }

    /** Records the outcome. decidedBy is null for automatic approvals. */
    public void decide(long id, ExpenseStatus status, String decidedBy) {
        jdbc.sql("""
                update expense
                set status = :status, decided_by = :by, decided_at = current_timestamp
                where id = :id""")
            .param("status", status.name())
            .param("by", decidedBy)
            .param("id", id)
            .update();
    }

    public Optional<Expense> findById(long id) {
        return jdbc.sql(SELECT + " where id = :id").param("id", id).query(MAPPER).optional();
    }

    public Optional<Expense> findByProcessInstanceId(String processInstanceId) {
        return jdbc.sql(SELECT + " where process_instance_id = :pi").param("pi", processInstanceId)
                .query(MAPPER).optional();
    }

    public List<Expense> findAll() {
        return jdbc.sql(SELECT + " order by created_at desc, id desc").query(MAPPER).list();
    }

    public List<Expense> findByEmployee(String employee) {
        return jdbc.sql(SELECT + " where employee = :employee order by created_at desc, id desc")
                .param("employee", employee).query(MAPPER).list();
    }

    private static java.time.LocalDateTime toLocal(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime();
    }
}
