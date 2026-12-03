package com.example.expense;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** Plain SQL access to process_model (drafts) and process_publication (V5__create_process_model_tables.sql). */
@Repository
public class ProcessModelRepository {

    public record Draft(String modelKey, String xml, LocalDateTime updatedAt, String updatedBy) {}

    public record Publication(String modelKey, int version, String processDefinitionId, String deploymentId,
                              LocalDateTime publishedAt, String publishedBy) {}

    private final JdbcClient jdbc;

    public ProcessModelRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Draft> findDraft(String key) {
        return jdbc.sql("select model_key, draft_xml, updated_at, updated_by from process_model where model_key = :key")
                .param("key", key)
                .query((rs, i) -> new Draft(rs.getString(1), rs.getString(2),
                        rs.getTimestamp(3).toLocalDateTime(), rs.getString(4)))
                .optional();
    }

    public List<String> draftKeys() {
        return jdbc.sql("select model_key from process_model order by model_key").query(String.class).list();
    }

    public void saveDraft(String key, String xml, String user) {
        int updated = jdbc.sql("""
                update process_model set draft_xml = :xml, updated_at = current_timestamp, updated_by = :by
                where model_key = :key""")
                .param("key", key).param("xml", xml).param("by", user).update();
        if (updated == 0) {
            jdbc.sql("insert into process_model (model_key, draft_xml, updated_by) values (:key, :xml, :by)")
                    .param("key", key).param("xml", xml).param("by", user).update();
        }
    }

    public void deleteDraft(String key) {
        jdbc.sql("delete from process_model where model_key = :key").param("key", key).update();
    }

    public void addPublication(Publication p) {
        jdbc.sql("""
                insert into process_publication (model_key, process_version, process_definition_id, deployment_id, published_by)
                values (:key, :version, :pd, :dep, :by)""")
                .param("key", p.modelKey()).param("version", p.version())
                .param("pd", p.processDefinitionId()).param("dep", p.deploymentId())
                .param("by", p.publishedBy())
                .update();
    }

    public List<Publication> publications(String key) {
        return jdbc.sql("""
                select model_key, process_version, process_definition_id, deployment_id, published_at, published_by
                from process_publication where model_key = :key order by process_version desc""")
                .param("key", key)
                .query((rs, i) -> new Publication(rs.getString(1), rs.getInt(2), rs.getString(3), rs.getString(4),
                        rs.getTimestamp(5).toLocalDateTime(), rs.getString(6)))
                .list();
    }
}
