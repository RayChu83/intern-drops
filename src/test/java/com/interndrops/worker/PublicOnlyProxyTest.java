package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PublicOnlyProxyTest {

	private final TestSite site = new TestSite();
	private final PublicOnlyProxy lenient = TestSettings.localProxy();
	private final PublicOnlyProxy real;

	PublicOnlyProxyTest() throws IOException {
		real = new PublicOnlyProxy(TestSettings.timeouts(Duration.ofSeconds(5), Duration.ofSeconds(5)));
	}

	@AfterEach
	void stop() throws IOException {
		site.close();
		lenient.close();
		real.close();
	}

	@Test
	void forwardsAnAllowedRequestAndThenCloses() throws IOException {
		site.page("/a", "first");
		site.page("/b", "second");
		String request = "GET " + site.url("/a") + " HTTP/1.1\r\nHost: x\r\nProxy-Connection: keep-alive\r\n\r\n"
				+ "GET http://10.0.0.1/ HTTP/1.1\r\nHost: x\r\n\r\n";

		assertThat(send(lenient, request)).startsWith("HTTP/1.1 200").contains("Connection: close\r\n")
				.endsWith("first");
		assertThat(site.requests()).contains("/a").doesNotContain("/b");
	}

	@Test
	void tunnelsToAnAllowedAddress() throws IOException {
		site.page("/a", "first");
		URI url = site.url("/a");
		String request = "CONNECT 127.0.0.1:" + url.getPort() + " HTTP/1.1\r\n\r\n"
				+ "GET /a HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n";

		assertThat(send(lenient, request)).startsWith("HTTP/1.1 200").endsWith("first");
	}

	@ParameterizedTest
	@ValueSource(strings = { "127.0.0.1", "localhost", "[::1]", "0.0.0.0", "2130706433" })
	void refusesThisMachineUnderAnyName(String host) throws IOException {
		int port = site.url("/").getPort();

		assertThat(send(real, "GET http://" + host + ":" + port + "/a HTTP/1.1\r\n\r\n")).startsWith("HTTP/1.1 403");
		assertThat(send(real, "CONNECT " + host + ":" + port + " HTTP/1.1\r\n\r\n")).startsWith("HTTP/1.1 403");
		assertThat(site.requests()).isEmpty();
	}

	@Test
	void answersAnUnreachableHostDifferentlyFromABlockedOne() throws IOException {
		assertThat(send(real, "CONNECT nowhere.invalid:443 HTTP/1.1\r\n\r\n")).startsWith("HTTP/1.1 502");
		assertThat(send(lenient, "CONNECT 127.0.0.1:1 HTTP/1.1\r\n\r\n")).startsWith("HTTP/1.1 502");
	}

	@ParameterizedTest
	@ValueSource(strings = { "GET /a HTTP/1.1", "GET ftp://example.com/ HTTP/1.1", "CONNECT 127.0.0.1:99999 HTTP/1.1",
			"nonsense" })
	void refusesWhatIsNotAProxyRequest(String requestLine) throws IOException {
		assertThat(send(lenient, requestLine + "\r\n\r\n")).startsWith("HTTP/1.1 400");
	}

	private static String send(PublicOnlyProxy proxy, String request) throws IOException {
		try (Socket socket = new Socket(proxy.address().getAddress(), proxy.address().getPort())) {
			socket.setSoTimeout(10_000);
			socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
			return new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
		}
	}
}
