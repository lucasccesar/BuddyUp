package com.buddyup.api.notifications.internal;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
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
	private static final String ACTIVITY_JSON = "application/vnd.buddyup.notifications+json";
	private static final MediaType ACTIVITY_MEDIA_TYPE = MediaType.valueOf(ACTIVITY_JSON);

	private final ActiveAccountSession accounts;
	private final NotificationService notifications;

	NotificationController(ActiveAccountSession accounts, NotificationService notifications) {
		this.accounts = accounts;
		this.notifications = notifications;
	}

	@GetMapping(produces = {MediaType.APPLICATION_JSON_VALUE, ACTIVITY_JSON})
	ResponseEntity<NoticePage> list(HttpServletRequest request, @RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "20") int limit) {
		boolean includeFriends = acceptsFriendActivities(request);
		return representation(includeFriends)
				.body(notifications.list(accounts.activeAccount(request, false), includeFriends, cursor, limit));
	}

	@PutMapping("/inbox/{notificationId}/read")
	ResponseEntity<Void> markRead(HttpServletRequest request, @PathVariable UUID notificationId) {
		notifications.markRead(accounts.activeAccount(request, true), notificationId, acceptsFriendActivities(request));
		return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
	}

	@GetMapping(path = "/inbox/{notificationId}", produces = {MediaType.APPLICATION_JSON_VALUE, ACTIVITY_JSON})
	ResponseEntity<NoticeItem> get(HttpServletRequest request, @PathVariable UUID notificationId) {
		boolean includeFriends = acceptsFriendActivities(request);
		return representation(includeFriends)
				.body(notifications.get(accounts.activeAccount(request, false), notificationId, includeFriends));
	}

	@GetMapping(path = "/preferences", produces = {MediaType.APPLICATION_JSON_VALUE, ACTIVITY_JSON})
	ResponseEntity<List<NoticePreference>> preferences(HttpServletRequest request) {
		boolean includeFriends = acceptsFriendActivities(request);
		return representation(includeFriends).body(notifications.preferences(accounts.activeAccount(request, false), includeFriends));
	}

	@PutMapping(path = "/preferences/{kind}", produces = {MediaType.APPLICATION_JSON_VALUE, ACTIVITY_JSON})
	ResponseEntity<NoticePreference> updatePreference(HttpServletRequest request, @PathVariable NoticeKind kind,
			@Valid @RequestBody UpdateNoticePreference body) {
		boolean includeFriends = acceptsFriendActivities(request);
		return representation(includeFriends)
				.body(notifications.updatePreference(accounts.activeAccount(request, true), kind, body, includeFriends));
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

	private ResponseEntity.BodyBuilder representation(boolean includeFriends) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).varyBy(HttpHeaders.ACCEPT)
				.contentType(includeFriends ? ACTIVITY_MEDIA_TYPE : MediaType.APPLICATION_JSON);
	}

	private boolean acceptsFriendActivities(HttpServletRequest request) {
		try {
			return Collections.list(request.getHeaders(HttpHeaders.ACCEPT)).stream()
					.flatMap(header -> MediaType.parseMediaTypes(header).stream())
					.anyMatch(type -> type.equalsTypeAndSubtype(ACTIVITY_MEDIA_TYPE) && type.getQualityValue() > 0);
		} catch (InvalidMediaTypeException invalid) {
			throw NotificationFailure.invalid();
		}
	}
}
