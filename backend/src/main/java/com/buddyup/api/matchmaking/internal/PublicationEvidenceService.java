package com.buddyup.api.matchmaking.internal;

import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.matchmaking.ReportablePublications;

import tools.jackson.databind.ObjectMapper;

@Service
class PublicationEvidenceService implements ReportablePublications {
	private final PublicationService publications;
	private final ObjectMapper json;

	PublicationEvidenceService(PublicationService publications, ObjectMapper json) {
		this.publications = publications;
		this.json = json;
	}

	@Override
	@Transactional
	public Optional<Snapshot> findReportablePublication(UUID viewer, UUID publicationId) {
		try {
			var publication = publications.lockReportablePublication(viewer, publicationId);
			return Optional.of(new Snapshot(publication.revision(), json.valueToTree(publication)));
		} catch (PublicationFailure failure) {
			if ("PUBLICATION_NOT_FOUND".equals(failure.code)) return Optional.empty();
			throw failure;
		}
	}
}
