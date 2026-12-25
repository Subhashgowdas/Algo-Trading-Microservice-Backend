package com.algotrade.email.template.store;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;

import com.algotrade.email.template.EmailCategory;
import com.algotrade.email.template.EmailTemplate;
import com.algotrade.email.template.EmailTemplateSource;

/** The service's {@code email_templates} table, in plain SQL. */
public class JdbcEmailTemplateStore implements EmailTemplateSource {

	private static final String COLUMNS = "code, category, description, subject, html, text, active, version, updated_by, updated_at";

	private final JdbcClient jdbc;

	public JdbcEmailTemplateStore(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** The template emails are made from: active ones only. */
	@Override
	public Optional<EmailTemplate> find(String code) {
		return get(code).filter(StoredEmailTemplate::active).map(StoredEmailTemplate::template);
	}

	public Optional<StoredEmailTemplate> get(String code) {
		return jdbc.sql("SELECT " + COLUMNS + " FROM email_templates WHERE code = :code").param("code", code)
				.query(JdbcEmailTemplateStore::row).optional();
	}

	public List<StoredEmailTemplate> all() {
		return jdbc.sql("SELECT " + COLUMNS + " FROM email_templates ORDER BY category, code")
				.query(JdbcEmailTemplateStore::row).list();
	}

	/** @return false when the code is taken */
	public boolean insert(StoredEmailTemplate t) {
		return write("""
				INSERT INTO email_templates (code, category, description, subject, html, text, active, version, updated_by, updated_at)
				VALUES (:code, :category, :description, :subject, :html, :text, :active, 1, :by, :at)
				ON CONFLICT (code) DO NOTHING
				""", t);
	}

	/** @return false when {@code t.version()} is no longer the stored one: somebody changed or deleted it since */
	public boolean update(StoredEmailTemplate t) {
		return write("""
				UPDATE email_templates
				SET category = :category, description = :description, subject = :subject, html = :html, text = :text,
				    active = :active, version = version + 1, updated_by = :by, updated_at = :at
				WHERE code = :code AND version = :version
				""", t);
	}

	public boolean delete(String code) {
		return jdbc.sql("DELETE FROM email_templates WHERE code = :code").param("code", code).update() == 1;
	}

	private boolean write(String sql, StoredEmailTemplate t) {
		return jdbc.sql(sql).param("code", t.code()).param("category", t.category().name())
				.param("description", t.description()).param("subject", t.subject()).param("html", t.html())
				.param("text", t.text()).param("active", t.active()).param("version", t.version())
				.param("by", t.updatedBy()).param("at", Timestamp.from(t.updatedAt())).update() == 1;
	}

	private static StoredEmailTemplate row(ResultSet rs, int index) throws SQLException {
		Instant updatedAt = rs.getTimestamp("updated_at").toInstant();
		return new StoredEmailTemplate(rs.getString("code"), EmailCategory.valueOf(rs.getString("category")),
				rs.getString("description"), rs.getString("subject"), rs.getString("html"), rs.getString("text"),
				rs.getBoolean("active"), rs.getInt("version"), rs.getString("updated_by"), updatedAt);
	}
}
