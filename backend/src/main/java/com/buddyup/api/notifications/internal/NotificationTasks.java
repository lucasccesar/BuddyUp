package com.buddyup.api.notifications.internal;

import java.util.UUID;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.buddyup.api.tasks.TaskHandler;

import tools.jackson.databind.JsonNode;

@Configuration(proxyBeanMethods = false)
class NotificationTasks {
	static final String PUSH = "notification.push";
	static final String RECEIPT = "notification.push-receipt";
	static final String EMAIL = "notification.email";

	@Bean
	TaskHandler pushNotificationTask(NotificationDelivery delivery) {
		return new Handler(PUSH, delivery::push);
	}

	@Bean
	TaskHandler pushReceiptTask(NotificationDelivery delivery) {
		return new Handler(RECEIPT, delivery::receipt);
	}

	@Bean
	TaskHandler emailNotificationTask(NotificationDelivery delivery) {
		return new Handler(EMAIL, delivery::email);
	}

	@FunctionalInterface
	private interface DeliveryCommand {
		void run(JsonNode payload) throws Exception;
	}

	private record Handler(String taskType, DeliveryCommand command) implements TaskHandler {
		@Override
		public void handle(UUID taskId, JsonNode payload) throws Exception {
			command.run(payload);
		}
	}
}
