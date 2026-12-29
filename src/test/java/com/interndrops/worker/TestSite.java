package com.interndrops.worker;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.Inet6Address;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** A web site on this machine, at 127.0.0.1 unless told otherwise. */
final class TestSite implements AutoCloseable {

	private final Map<String, Handler> pages = new ConcurrentHashMap<>();
	private final Queue<String> requests = new ConcurrentLinkedQueue<>();
	private final HttpServer server;

	interface Handler {
		void handle(HttpExchange exchange) throws IOException, InterruptedException;
	}

	TestSite() {
		this("127.0.0.1");
	}

	TestSite(String address) {
		try {
			server = HttpServer.create(new InetSocketAddress(address, 0), 0);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
		server.createContext("/", exchange -> {
			String path = exchange.getRequestURI().getPath();
			requests.add(path);
			try (exchange) {
				pages.getOrDefault(path, missing -> missing.sendResponseHeaders(404, -1)).handle(exchange);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		});
		server.start();
	}

	URI on(String path, Handler handler) {
		pages.put(path, handler);
		return url(path);
	}

	URI page(String path, String html) {
		return on(path, exchange -> answer(exchange, 200, "text/html; charset=utf-8", html));
	}

	URI status(String path, int status) {
		return on(path, exchange -> answer(exchange, status, "text/html", "<p>Status " + status + "</p>"));
	}

	URI redirect(String path, String location) {
		return on(path, exchange -> {
			exchange.getResponseHeaders().add("Location", location);
			exchange.sendResponseHeaders(302, -1);
		});
	}

	URI url(String path) {
		String host = server.getAddress().getAddress() instanceof Inet6Address ? "[::1]" : "127.0.0.1";
		return URI.create("http://" + host + ":" + server.getAddress().getPort() + path);
	}

	Queue<String> requests() {
		return requests;
	}

	static void answer(HttpExchange exchange, int status, String type, String text) throws IOException {
		byte[] body = text.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", type);
		exchange.sendResponseHeaders(status, body.length);
		exchange.getResponseBody().write(body);
	}

	@Override
	public void close() {
		server.stop(0);
	}
}
