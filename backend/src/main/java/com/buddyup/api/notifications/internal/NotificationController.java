package com.buddyup.api.notifications.internal;

import java.util.List;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.buddyup.api.accounts.ActiveAccountSession;

@RestController
@RequestMapping("/v1/notifications")
class NotificationController {
	private final ActiveAccountSession accounts;
	private final NotificationService notifications;

	NotificationController(ActiveAccountSession accounts, NotificationService notifications) {
		this.accounts = accounts;
		this.notifications = notifications;
	}

	@GetMapping
	ResponseEntity<NoticePage> list(HttpServletRequest request, @RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "20") int limit) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(notifications.list(accounts.activeAccount(request, false), cursor, limit));
	}

	@PutMapping("/inbox/{notificationId}/read")
	ResponseEntity<Void> markRead(HttpServletRequest request, @PathVariable UUID notificationId) {
		notifications.markRead(accounts.activeAccount(request, true), notificationId);
		return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
	}

	@GetMapping("/inbox/{notificationId}")
	ResponseEntity<NoticeItem> get(HttpServletRequest request, @PathVariable UUID notificationId) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(notifications.get(accounts.activeAccount(request, false), notificationId));
	}

	@GetMapping("/preferences")
	ResponseEntity<List<NoticePreference>> preferences(HttpServletRequest request) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(notifications.preferences(accounts.activeAccount(request, false)));
	}

	@PutMapping("/preferences/{kind}")
	ResponseEntity<NoticePreference> updatePreference(HttpServletRequest request, @PathVariable NoticeKind kind,
			@Valid @RequestBody UpdateNoticePreference body) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(notifications.updatePreference(accounts.activeAccount(request, true), kind, body));
	}

	@PutMapping("/push-devices")
	ResponseEntity<PushDevice> registerPushDevice(HttpServletRequest request, @Valid @RequestBody RegisterPushDevice body) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(notifications.register(accounts.activeNativeSession(request), body.token()));
	}

	@DeleteMapping("/push-devices/{deviceId}")
	ResponseEntity<Void> unregisterPushDevice(HttpServletRequest request, @PathVariable UUID deviceId) {
		notifications.unregister(accounts.activeNativeSession(request), deviceId);
		return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
	}
}
