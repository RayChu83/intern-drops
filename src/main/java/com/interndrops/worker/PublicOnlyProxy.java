package com.interndrops.worker;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * A forward proxy on loopback that refuses internal addresses. Downloads and the browser both go through it, so
 * redirects and page resources are checked too. It connects to the very address it checked: a second DNS lookup
 * could answer differently.
 */
@Component
public class PublicOnlyProxy implements AutoCloseable {

	private static final int MAX_HEAD_LENGTH = 256 * 1024;

	private static final Pattern TUNNEL = Pattern.compile("CONNECT (?<host>.+):(?<port>\\d{1,5}) HTTP/1\\.\\d");

	private static final Pattern PLAIN_HTTP = Pattern.compile("(?<method>[A-Z]+) (?i:http)://"
			+ "(?<host>\\[[^]]+]|[^/?#:@ ]+)(:(?<port>\\d{1,5}))?(?<path>[/?][^ ]*)? HTTP/1\\.\\d");

	private static final Pattern HOP_BY_HOP = Pattern.compile(
			"(?im)^(Connection|Proxy-Connection|Keep-Alive|Upgrade|HTTP2-Settings):.*\\r\\n");

	private static final Logger log = LoggerFactory.getLogger(PublicOnlyProxy.class);

	private final ServerSocket server;
	private final int timeoutMillis;
	private final Predicate<InetAddress> allowed;

	@Autowired
	public PublicOnlyProxy(WorkerSettings settings) throws IOException {
		this(settings, PublicAddress::isPublic);
	}

	PublicOnlyProxy(WorkerSettings settings, Predicate<InetAddress> allowed) throws IOException {
		this.allowed = allowed;
		this.timeoutMillis = Math.toIntExact(settings.requestTimeout().toMillis());
		this.server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
		Thread.ofVirtual().name("public-only-proxy").start(this::accept);
	}

	public InetSocketAddress address() {
		return (InetSocketAddress) server.getLocalSocketAddress();
	}

	/** For Chromium, which reports a blocked host and an unreachable one the same way. */
	boolean blocks(String host) {
		try {
			return hasInternal(InetAddress.getAllByName(host));
		}
		catch (UnknownHostException e) {
			return false;
		}
	}

	private boolean hasInternal(InetAddress[] addresses) {
		return !Arrays.stream(addresses).allMatch(allowed);
	}

	@Override
	public void close() throws IOException {
		server.close();
	}

	private void accept() {
		while (!server.isClosed()) {
			try {
				Socket client = server.accept();
				Thread.ofVirtual().start(() -> serve(client));
			}
			catch (IOException e) {
				if (!server.isClosed()) {
					log.warn("Proxy could not accept a connection", e);
				}
			}
		}
	}

	private void serve(Socket client) {
		try (client) {
			client.setSoTimeout(timeoutMillis);
			InputStream fromClient = new BufferedInputStream(client.getInputStream());
			String head = readHead(fromClient);
			client.setSoTimeout(0);
			try {
				String requestLine = head.substring(0, head.indexOf("\r\n"));
				Matcher tunnel = TUNNEL.matcher(requestLine);
				Matcher plain = PLAIN_HTTP.matcher(requestLine);
				if (tunnel.matches()) {
					tunnel(client, fromClient, connect(tunnel.group("host"), tunnel.group("port")));
				}
				else if (plain.matches()) {
					forward(client, fromClient, connect(plain.group("host"), plain.group("port")), plain, head);
				}
				else {
					throw new RefusedException("400 Bad Request", requestLine);
				}
			}
			catch (RefusedException e) {
				log.warn("Proxy answered {}: {}", e.status, e.getMessage());
				write(client, "HTTP/1.1 " + e.status + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
			}
		}
		catch (IOException e) {
			log.debug("Proxied connection ended early", e);
		}
	}

	private Socket connect(String host, String portText) throws RefusedException {
		int port = portText == null ? 80 : Integer.parseInt(portText);
		if (port > 65535) {
			throw new RefusedException("400 Bad Request", host + ":" + port);
		}
		InetAddress[] addresses;
		try {
			addresses = InetAddress.getAllByName(host);
		}
		catch (UnknownHostException e) {
			throw new RefusedException("502 Bad Gateway", "unknown host " + host);
		}
		if (hasInternal(addresses)) {
			throw new RefusedException("403 Forbidden", host + " has an internal address");
		}
		String failure = null;
		for (InetAddress address : addresses) {
			Socket target = new Socket();
			try {
				target.connect(new InetSocketAddress(address, port), timeoutMillis);
				return target;
			}
			catch (IOException e) {
				failure = address + ": " + e.getMessage();
				closeQuietly(target);
			}
		}
		throw new RefusedException("502 Bad Gateway", failure);
	}

	private static void tunnel(Socket client, InputStream fromClient, Socket target) throws IOException {
		try (target) {
			write(client, "HTTP/1.1 200 Connection Established\r\n\r\n");
			Thread.ofVirtual().start(() -> copyThenClose(fromClient, target));
			target.getInputStream().transferTo(client.getOutputStream());
			client.shutdownOutput();
		}
	}

	private static void forward(Socket client, InputStream fromClient, Socket target, Matcher request, String head)
			throws IOException {
		try (target) {
			String path = request.group("path") == null ? "/" : request.group("path");
			write(target, request.group("method") + " " + (path.startsWith("/") ? path : "/" + path) + " HTTP/1.1"
					+ closingHeaders(head));
			Thread.ofVirtual().start(() -> copyThenClose(fromClient, target));
			InputStream fromTarget = new BufferedInputStream(target.getInputStream());
			String answer = readHead(fromTarget);
			write(client, answer.substring(0, answer.indexOf("\r\n")) + closingHeaders(answer));
			fromTarget.transferTo(client.getOutputStream());
			client.shutdownOutput();
		}
	}

	/** Without a close, the client could reuse this connection for a different, unchecked host. */
	private static String closingHeaders(String head) {
		return HOP_BY_HOP.matcher(head.substring(head.indexOf("\r\n"), head.length() - 2)).replaceAll("")
				+ "Connection: close\r\n\r\n";
	}

	private static String readHead(InputStream in) throws IOException {
		StringBuilder head = new StringBuilder();
		while (head.length() < 4 || head.indexOf("\r\n\r\n", head.length() - 4) < 0) {
			int next = in.read();
			if (next < 0 || head.length() == MAX_HEAD_LENGTH) {
				throw new IOException("Incomplete HTTP head");
			}
			head.append((char) next);
		}
		return head.toString();
	}

	private static void write(Socket socket, String head) throws IOException {
		socket.getOutputStream().write(head.getBytes(StandardCharsets.ISO_8859_1));
	}

	private static void copyThenClose(InputStream in, Socket target) {
		try (target) {
			in.transferTo(target.getOutputStream());
		}
		catch (IOException e) {
			log.debug("Proxied upload ended early", e);
		}
	}

	private static void closeQuietly(Socket socket) {
		try {
			socket.close();
		}
		catch (IOException e) {
			log.debug("Could not close a failed connection", e);
		}
	}

	private static final class RefusedException extends IOException {

		private final String status;

		private RefusedException(String status, String message) {
			super(message);
			this.status = status;
		}
	}
}
