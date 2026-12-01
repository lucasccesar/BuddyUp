package com.buddyup.api.recognition.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

record CreateCompliment(@NotEmpty @Size(max = 50)
		List<@NotNull @Pattern(regexp = "[a-z][a-z0-9_-]{0,39}") String> categoryCodes) {}

record ComplimentOptions(UUID gameId, boolean canSend, boolean sent, OffsetDateTime expiresAt, List<String> categoryCodes) {}

record ComplimentTotal(UUID gameId, String categoryCode, long count) {}

record ComplimentTotals(List<ComplimentTotal> items) {}
