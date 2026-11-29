package com.buddyup.api.catalog.internal;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

record CatalogCursor(String nameKey, UUID id) {
    static CatalogCursor parse(String encoded) {
        if (encoded == null) return null;
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
            int separator = decoded.lastIndexOf('\0');
            if (separator < 0 || separator == decoded.length() - 1) throw new IllegalArgumentException();
            return new CatalogCursor(decoded.substring(0, separator), UUID.fromString(decoded.substring(separator + 1)));
        } catch (IllegalArgumentException error) {
            throw CatalogFailure.invalidPagination();
        }
    }

    String encode() {
        String value = nameKey + '\0' + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
}
