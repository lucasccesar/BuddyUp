package com.buddyup.api.matchmaking;

import java.util.UUID;

public interface InvitationDelivery {
	boolean canAcceptInvitation(UUID recipientId, UUID invitationId);
}
