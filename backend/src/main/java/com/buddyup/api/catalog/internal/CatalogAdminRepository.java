package com.buddyup.api.catalog.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.buddyup.api.catalog.CatalogAdministration.Batch;
import com.buddyup.api.catalog.CatalogAdministration.BatchDetails;
import com.buddyup.api.catalog.CatalogModesDisabled.ModeKey;

import tools.jackson.databind.ObjectMapper;

@Repository
class CatalogAdminRepository {
	private static final String BATCH_COLUMNS = "id, filename, sha256, status, created_at, applied_at, applied_by, reason";
	private final JdbcTemplate jdbc;
	private final ObjectMapper json;

	CatalogAdminRepository(JdbcTemplate jdbc, ObjectMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	void lockForChange() {
		jdbc.query("select pg_advisory_xact_lock(hashtext('buddyup:initial-catalog')::bigint)", row -> {});
	}

	List<Batch> listBatches(CatalogCursor cursor, OffsetDateTime cursorTime, int fetch) {
		var select = "select " + BATCH_COLUMNS + " from buddyup.catalog_import_batch ";
		var order = "order by created_at desc, id desc limit ?";
		return cursor == null ? jdbc.query(select + order, CatalogAdminRepository::batch, fetch)
				: jdbc.query(select + "where (created_at, id) < (?, ?) " + order,
						CatalogAdminRepository::batch, cursorTime, cursor.id(), fetch);
	}

	BatchDetails getBatch(UUID id) {
		return jdbc.query("select " + BATCH_COLUMNS + ", sources, preview, errors from buddyup.catalog_import_batch where id = ?",
				(row, index) -> new BatchDetails(batch(row, index), json.readTree(row.getString("sources")),
						json.readTree(row.getString("preview")), json.readTree(row.getString("errors"))), id)
				.stream().findFirst().orElse(null);
	}

	boolean previewIsCurrent(UUID id) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				select base_revision = (select revision from buddyup.catalog_change_revision where singleton)
				   and base_snapshot_sha is not distinct from (select sha256 from buddyup.catalog_initial_snapshot)
				from buddyup.catalog_import_batch where id = ?
				""", Boolean.class, id));
	}

	void applyPayload(UUID id) {
		jdbc.queryForObject("select buddyup.catalog_process_batch(payload, true)::text from buddyup.catalog_import_batch where id = ?",
				String.class, id);
		jdbc.execute("set constraints all immediate");
	}

	void recordApplication(UUID batchId, UUID actor, String reason, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.catalog_import_batch set status = 'APPLIED', applied_at = ?, applied_by = ?, reason = ?, payload = null
				where id = ?
				""", now, actor, reason, batchId);
	}

	void advanceRevision() {
		jdbc.update("update buddyup.catalog_change_revision set revision = revision + 1 where singleton");
	}

	Set<ModeKey> activeModes() {
		return new HashSet<>(jdbc.query("""
				select m.source_catalog, m.game_id, m.id from buddyup.catalog_game_modes m
				join buddyup.catalog_games g on g.source_catalog = m.source_catalog and g.id = m.game_id
				where m.is_active and g.is_active
				""", (row, index) -> modeKey(row)));
	}

	AdminMode findMode(UUID publicId) {
		return jdbc.query("""
				select source_catalog, game_id, id, is_active from buddyup.catalog_game_modes
				where md5(jsonb_build_array('game_modes', source_catalog, id)::text)::uuid = ?
				""", (row, index) -> new AdminMode(modeKey(row), row.getBoolean("is_active")), publicId)
				.stream().findFirst().orElse(null);
	}

	void deactivate(ModeKey mode, UUID actor, String reason, OffsetDateTime now) {
		jdbc.update("update buddyup.catalog_game_modes set is_active = false where source_catalog = ? and id = ?",
				mode.sourceCatalog(), mode.modeId());
		jdbc.update("""
				insert into buddyup.catalog_mode_audit (id, actor_id, source_catalog, mode_id, occurred_at, reason)
				values (?, ?, ?, ?, ?, ?)
				""", UUID.randomUUID(), actor, mode.sourceCatalog(), mode.modeId(), now, reason);
	}

	private static Batch batch(ResultSet row, int index) throws SQLException {
		return new Batch(row.getObject("id", UUID.class), row.getString("filename"), row.getString("sha256"), row.getString("status"),
				row.getObject("created_at", OffsetDateTime.class), row.getObject("applied_at", OffsetDateTime.class),
				row.getObject("applied_by", UUID.class), row.getString("reason"));
	}

	private static ModeKey modeKey(ResultSet row) throws SQLException {
		return new ModeKey(row.getString("source_catalog"), row.getObject("game_id", UUID.class), row.getObject("id", UUID.class));
	}

	record AdminMode(ModeKey key, boolean active) {}
}
