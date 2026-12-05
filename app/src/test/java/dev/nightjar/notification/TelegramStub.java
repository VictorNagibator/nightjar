package dev.nightjar.notification;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpServer;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Stands in for the Bot API. Every sendMessage succeeds unless a reply was queued. */
class TelegramStub {

	static final String TOKEN = "1:stub-token";

	final List<String> sent = new CopyOnWriteArrayList<>();

	final Queue<String> sendReplies = new ConcurrentLinkedQueue<>();

	final Queue<String> updates = new ConcurrentLinkedQueue<>();

	private final HttpServer server;

	TelegramStub() throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
		server.createContext("/bot" + TOKEN + "/", exchange -> {
			String body = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
			String path = exchange.getRequestURI().getPath();
			String reply;
			if (path.endsWith("/getMe")) {
				reply = "{\"ok\":true,\"result\":{\"id\":1,\"username\":\"stub_bot\"}}";
			}
			else if (path.endsWith("/getUpdates")) {
				String update = updates.poll();
				reply = "{\"ok\":true,\"result\":[" + (update != null ? update : "") + "]}";
			}
			else {
				String queued = sendReplies.poll();
				if (queued == null) {
					sent.add(body);
				}
				reply = queued != null ? queued : "{\"ok\":true,\"result\":{\"message_id\":1}}";
			}
			byte[] bytes = reply.getBytes(UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(reply.contains("\"ok\":true") ? 200 : 400, bytes.length);
			exchange.getResponseBody().write(bytes);
			exchange.close();
		});
		server.start();
	}

	String url() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	void receive(long updateId, long chatId, String text) {
		updates.add("{\"update_id\":%d,\"message\":{\"message_id\":1,\"chat\":{\"id\":%d,\"type\":\"private\"},\"text\":\"%s\"}}"
			.formatted(updateId, chatId, text));
	}

	void reset() {
		sent.clear();
		sendReplies.clear();
		updates.clear();
	}

}
