package com.buddyup.api.accounts.internal;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import com.buddyup.api.catalog.CatalogAdminFailure;
import com.buddyup.api.catalog.CatalogAdministration.BatchDetails;
import com.buddyup.api.catalog.CatalogAdministration.BatchPage;

@RestController
@RequestMapping("/v1/admin/catalog")
class CatalogStaffController {
	private static final Logger LOG = LoggerFactory.getLogger(CatalogStaffController.class);
	private final AccountCredentials credentials;
	private final CatalogStaffService staff;

	CatalogStaffController(AccountCredentials credentials, CatalogStaffService staff) {
		this.credentials = credentials;
		this.staff = staff;
	}

	@GetMapping("/batches")
	ResponseEntity<BatchPage> listCatalogBatches(@RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "20") int limit, HttpServletRequest request) {
		var batches = staff.listBatches(credentials.credential(request, false), cursor, limit);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(batches);
	}

	@GetMapping("/batches/{batchId}")
	ResponseEntity<BatchDetails> getCatalogBatch(@PathVariable UUID batchId, HttpServletRequest request) {
		var batch = staff.getBatch(credentials.credential(request, false), batchId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(batch);
	}

	@PostMapping("/batches/{batchId}/apply")
	ResponseEntity<BatchDetails> applyCatalogBatch(@PathVariable UUID batchId, @Valid @RequestBody ChangeReason body,
			HttpServletRequest request) {
		var credential = credentials.credential(request, true);
		staff.verifyAccess(credential);
		var batch = staff.applyBatch(credential, batchId, body.reason());
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(batch);
	}

	@PostMapping("/modes/{modeId}/deactivate")
	ResponseEntity<Void> deactivateCatalogMode(@PathVariable UUID modeId, @Valid @RequestBody ChangeReason body,
			HttpServletRequest request) {
		var credential = credentials.credential(request, true);
		staff.verifyAccess(credential);
		staff.deactivateMode(credential, modeId, body.reason());
		return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
	}

	@ExceptionHandler(CatalogAdminFailure.class)
	ResponseEntity<ProblemDetail> handleFailure(CatalogAdminFailure failure) {
		return problem(failure.status(), failure.code());
	}

	@ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
			MethodArgumentTypeMismatchException.class})
	ResponseEntity<ProblemDetail> handleInvalidRequest() {
		return problem(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
	}

	@ExceptionHandler(org.springframework.dao.DataAccessException.class)
	ResponseEntity<ProblemDetail> handlePersistenceFailure(org.springframework.dao.DataAccessException failure) {
		LOG.error("Catalog administration persistence failed ({})", failure.getClass().getSimpleName());
		return problem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR");
	}

	private ResponseEntity<ProblemDetail> problem(HttpStatus status, String code) {
		var body = ProblemDetail.forStatus(status);
		body.setProperty("code", code);
		return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(body);
	}

	record ChangeReason(@NotBlank @Size(max = 240) String reason) {}
}
