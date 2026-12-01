package com.buddyup.api.recognition.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.buddyup.api.catalog.CatalogProfileReferences.Game;

@Repository
class ComplimentRepository {
	private final JdbcTemplate jdbc;

	ComplimentRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	List<String> categoryCodes(Game game, boolean lock) {
		return jdbc.queryForList("""
				select code from buddyup.compliment_category
				where source_catalog = ? and game_id = ? and is_active
				order by code
				""" + (lock ? "for share" : ""), String.class, game.sourceCatalog(), game.rawId());
	}

	Set<UUID> sentBy(UUID interactionId) {
		return Set.copyOf(jdbc.queryForList("""
				select sender_id from buddyup.compliment where interaction_id = ?
				""", UUID.class, interactionId));
	}

	boolean record(UUID interactionId, UUID sender, UUID recipient, Game game, List<String> categories, OffsetDateTime now) {
		var id = UUID.randomUUID();
		int written = jdbc.update("""
				insert into buddyup.compliment (id, interaction_id, sender_id, recipient_id, source_catalog, game_id, created_at)
				values (?, ?, ?, ?, ?, ?, ?)
				on conflict on constraint uq_compliment_interaction_direction do nothing
				""", id, interactionId, sender, recipient, game.sourceCatalog(), game.rawId(), now);
		if (written == 0) return false;
		jdbc.batchUpdate("""
				insert into buddyup.compliment_selection (compliment_id, source_catalog, game_id, category_code)
				values (?, ?, ?, ?)
				""", categories.stream().map(code -> new Object[] {id, game.sourceCatalog(), game.rawId(), code}).toList());
		return true;
	}

	List<ComplimentTotal> totals(UUID recipient) {
		return jdbc.query("""
				select md5(jsonb_build_array('games', c.source_catalog, c.game_id)::text)::uuid as public_game_id,
				       selection.category_code, count(*) as total
				from buddyup.compliment c
				join buddyup.compliment_selection selection on selection.compliment_id = c.id
				where c.recipient_id = ?
				group by c.source_catalog, c.game_id, selection.category_code
				order by public_game_id, selection.category_code
				""", (row, index) -> new ComplimentTotal(row.getObject("public_game_id", UUID.class),
						row.getString("category_code"), row.getLong("total")), recipient);
	}
}
