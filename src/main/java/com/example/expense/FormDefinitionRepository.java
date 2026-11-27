package com.example.expense;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/** Plain SQL access to the form_definition table (created by V4__create_form_definition_table.sql). */
@Repository
public class FormDefinitionRepository {

    public record Row(String formKey, int version, String schemaJson, LocalDateTime createdAt, String createdBy) {}

    private static final String SELECT = """
            select form_key, form_version, schema_json, created_at, created_by
            from form_definition""";

    private static final RowMapper<Row> MAPPER = (rs, i) -> new Row(
            rs.getString("form_key"),
            rs.getInt("form_version"),
            rs.getString("schema_json"),
            rs.getTimestamp("created_at").toLocalDateTime(),
            rs.getString("created_by"));

    private final JdbcClient jdbc;

    public FormDefinitionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Row> latest(String formKey) {
        return jdbc.sql(SELECT + " where form_key = :key order by form_version desc fetch first 1 rows only")
                .param("key", formKey).query(MAPPER).optional();
    }

    public Optional<Row> find(String formKey, int version) {
        return jdbc.sql(SELECT + " where form_key = :key and form_version = :version")
                .param("key", formKey).param("version", version).query(MAPPER).optional();
    }

    /**
     * Saves a new version and returns its number (1, 2, ...).
     * Two saves of the same key at the same moment: the unique constraint makes the second one fail.
     */
    public int insert(String formKey, String schemaJson, String createdBy) {
        int next = jdbc.sql("select coalesce(max(form_version), 0) + 1 from form_definition where form_key = :key")
                .param("key", formKey).query(Integer.class).single();
        jdbc.sql("""
                insert into form_definition (form_key, form_version, schema_json, created_by)
                values (:key, :version, :schema, :by)""")
            .param("key", formKey)
            .param("version", next)
            .param("schema", schemaJson)
            .param("by", createdBy)
            .update();
        return next;
    }

    /** form_key -> latest saved version */
    public Map<String, Integer> latestVersions() {
        return jdbc.sql("select form_key, max(form_version) as v from form_definition group by form_key")
                .query((rs, i) -> Map.entry(rs.getString("form_key"), rs.getInt("v")))
                .list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }
}
