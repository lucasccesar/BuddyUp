package com.buddyup.api.catalog;

import org.springframework.http.HttpStatus;

public class CatalogAdminFailure extends RuntimeException {
	private final HttpStatus status;

	public CatalogAdminFailure(HttpStatus status, String code) {
		super(code);
		this.status = status;
	}

	public HttpStatus status() {
		return status;
	}

	public String code() {
		return getMessage();
	}
}
