package com.buddyup.api.accounts.internal;

import java.util.List;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import org.hibernate.validator.constraints.UniqueElements;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.buddyup.api.accounts.StaffRole;

@RestController
class StaffRoleController {
	private static final Logger LOG = LoggerFactory.getLogger(StaffRoleController.class);
	private final AccountCredentials credentials;
	private final StaffRoleService roles;

	StaffRoleController(AccountCredentials credentials, StaffRoleService roles) {
		this.credentials = credentials;
		this.roles = roles;
	}

	@PutMapping("/v1/admin/accounts/{accountId}/roles")
	ResponseEntity<Void> replaceAccountRoles(@PathVariable UUID accountId, @Valid @RequestBody RoleChangeRequest body,
			HttpServletRequest request) {
		roles.replaceAccountRoles(credentials.credential(request, true), accountId, body.roles(), body.reason(),
				body.reauthenticationToken());
		return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
	}

	@ExceptionHandler(DataAccessException.class)
	ResponseEntity<ProblemDetail> handlePersistenceFailure(DataAccessException failure) {
		LOG.error("Staff role change persistence failed ({})", failure.getClass().getSimpleName());
		var problem = ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR);
		problem.setProperty("code", "INTERNAL_ERROR");
		return ResponseEntity.internalServerError().cacheControl(CacheControl.noStore()).body(problem);
	}

	record RoleChangeRequest(@NotNull @UniqueElements List<@NotNull StaffRole> roles, @NotBlank String reason,
			@NotBlank String reauthenticationToken) {}
}
