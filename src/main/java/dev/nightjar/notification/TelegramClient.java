package dev.nightjar.notification;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** The few methods of the Telegram Bot API that Nightjar needs. */
@Component
class TelegramClient {

	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

	private static final Duration READ_TIMEOUT = Duration.ofSeconds(10);

	private static final Duration LONG_POLL = Duration.ofSeconds(25);

	private final TelegramProperties properties;

	private final RestClient client = client(READ_TIMEOUT);

	private final RestClient longPollClient = client(LONG_POLL.plus(READ_TIMEOUT));

	private volatile String username;

	TelegramClient(TelegramProperties properties) {
		this.properties = properties;
	}

	boolean isConfigured() {
		return properties.configured();
	}

	String username() {
		if (username == null) {
			username = call(client, "getMe", Map.of(), new ParameterizedTypeReference<Response<Bot>>() {
			}).username();
		}
		return username;
	}

	void sendMessage(long chatId, String text) {
		// No parse_mode: names and URLs come from users and must not be markup.
		call(client, "sendMessage",
				Map.of("chat_id", chatId, "text", text, "link_preview_options", Map.of("is_disabled", true)),
				new ParameterizedTypeReference<Response<Object>>() {
				});
	}

	/** Waits for a while if there are no updates. Confirms all updates before the offset. */
	List<Update> getUpdates(long offset) {
		return call(longPollClient, "getUpdates",
				Map.of("offset", offset, "timeout", LONG_POLL.toSeconds(), "allowed_updates", List.of("message")),
				new ParameterizedTypeReference<Response<List<Update>>>() {
				});
	}

	private <T> T call(RestClient client, String method, Map<String, Object> body,
			ParameterizedTypeReference<Response<T>> type) {
		Response<T> response;
		try {
			URI uri = URI.create(properties.apiUrl() + "/bot" + properties.token() + "/" + method);
			response = client.post()
				.uri(uri)
				.contentType(MediaType.APPLICATION_JSON)
				.body(body)
				// Errors are described in the body, so every status is read the same way.
				.exchange((_, httpResponse) -> httpResponse.bodyTo(type));
		}
		catch (RuntimeException ex) {
			throw new TelegramException(TelegramException.NO_ANSWER,
					method + " failed with " + NestedExceptionUtils.getMostSpecificCause(ex).getClass().getSimpleName(),
					null);
		}
		if (response == null) {
			throw new TelegramException(TelegramException.NO_ANSWER, method + " returned nothing", null);
		}
		if (!response.ok()) {
			Integer retryAfter = response.parameters() != null ? response.parameters().retryAfter() : null;
			throw new TelegramException(
					response.errorCode() != null ? response.errorCode() : TelegramException.NO_ANSWER, response.description(),
					retryAfter != null ? Duration.ofSeconds(retryAfter) : null);
		}
		return response.result();
	}

	private static RestClient client(Duration readTimeout) {
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
				HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
		requestFactory.setReadTimeout(readTimeout);
		return RestClient.builder().requestFactory(requestFactory).build();
	}

	/** The error code is absent on success, which Jackson does not accept for an int. */
	record Response<T>(boolean ok, T result, @JsonProperty("error_code") Integer errorCode, String description,
			Parameters parameters) {
	}

	record Parameters(@JsonProperty("retry_after") Integer retryAfter) {
	}

	record Bot(String username) {
	}

	record Update(@JsonProperty("update_id") long updateId, Message message) {
	}

	record Message(Chat chat, String text) {
	}

	record Chat(long id, String type) {
	}

}
