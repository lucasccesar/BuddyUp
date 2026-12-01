package com.buddyup.api.catalog.internal;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.catalog.CatalogAdminFailure;
import com.buddyup.api.catalog.CatalogAdministration;
import com.buddyup.api.catalog.CatalogModesDisabled;

@Service
class CatalogAdminService implements CatalogAdministration {
	private final CatalogAdminRepository repository;
	private final ApplicationEventPublisher events;
	private final Clock clock;

	CatalogAdminService(CatalogAdminRepository repository, ApplicationEventPublisher events, Clock clock) {
		this.repository = repository;
		this.events = events;
		this.clock = clock;
	}

	@Override
	public BatchPage listBatches(String encoded, int limit) {
		if (limit < 1 || limit > 100 || encoded != null && encoded.length() > 128) throw invalidPagination();
		CatalogCursor cursor;
		OffsetDateTime time;
		try {
			cursor = CatalogCursor.parse(encoded);
			time = cursor == null ? null : OffsetDateTime.parse(cursor.nameKey());
		} catch (CatalogFailure | DateTimeException failure) {
			throw invalidPagination();
		}
		var rows = repository.listBatches(cursor, time, limit + 1);
		if (rows.size() <= limit) return new BatchPage(rows, null);
		var last = rows.get(limit - 1);
		return new BatchPage(rows.subList(0, limit), new CatalogCursor(last.createdAt().toString(), last.id()).encode());
	}

	@Override
	public BatchDetails getBatch(UUID id) {
		var batch = repository.getBatch(id);
		if (batch == null) throw new CatalogAdminFailure(HttpStatus.NOT_FOUND, "CATALOG_BATCH_NOT_FOUND");
		return batch;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void lockForChange() {
		repository.lockForChange();
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public BatchDetails applyBatch(UUID batchId, UUID actor, String reason) {
		var batch = getBatch(batchId);
		if ("APPLIED".equals(batch.batch().status())) return batch;
		if (!"READY".equals(batch.batch().status())) throw conflict("CATALOG_BATCH_INVALID");
		if (!repository.previewIsCurrent(batchId)) throw conflict("CATALOG_PREVIEW_STALE");
		var now = OffsetDateTime.now(clock);
		if (batch.preview().values().stream().anyMatch(row -> row.path("added").asLong() > 0 || row.path("updated").asLong() > 0)) {
			var disabled = repository.activeModes();
			try {
				repository.applyPayload(batchId);
			} catch (DataIntegrityViolationException failure) {
				throw conflict("CATALOG_BATCH_CONFLICT");
			}
			disabled.removeAll(repository.activeModes());
			repository.advanceRevision();
			if (!disabled.isEmpty()) events.publishEvent(new CatalogModesDisabled(List.copyOf(disabled), now));
		}
		repository.recordApplication(batchId, actor, reason, now);
		return getBatch(batchId);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void deactivateMode(UUID modeId, UUID actor, String reason) {
		var mode = repository.findMode(modeId);
		if (mode == null) throw new CatalogAdminFailure(HttpStatus.NOT_FOUND, "MODE_NOT_FOUND");
		if (!mode.active()) return;
		var now = OffsetDateTime.now(clock);
		repository.deactivate(mode.key(), actor, reason, now);
		repository.advanceRevision();
		events.publishEvent(new CatalogModesDisabled(List.of(mode.key()), now));
	}

	private static CatalogAdminFailure conflict(String code) {
		return new CatalogAdminFailure(HttpStatus.CONFLICT, code);
	}

	private static CatalogAdminFailure invalidPagination() {
		return new CatalogAdminFailure(HttpStatus.BAD_REQUEST, "INVALID_PAGINATION");
	}
}
