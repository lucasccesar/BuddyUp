package com.buddyup.api.accounts.internal;

record SocialProviderEndpoints(Endpoints google, Endpoints apple) {
	Endpoints forProvider(SocialProvider provider) {
		return provider == SocialProvider.GOOGLE ? google : apple;
	}

	record Endpoints(String authorization, String token, String keys) {}
}
