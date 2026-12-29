package com.interndrops.worker;

import java.io.IOException;
import java.net.InetAddress;
import java.time.Duration;

final class TestSettings {

	private TestSettings() {
	}

	static WorkerSettings timeouts(Duration request, Duration browser) {
		return new WorkerSettings(1, request, browser, request.plus(browser).multipliedBy(3), Duration.ofSeconds(1),
				Duration.ofSeconds(1));
	}

	/** Lets tests reach their own server at 127.0.0.1. Every other internal address stays blocked. */
	static PublicOnlyProxy localProxy() {
		try {
			return new PublicOnlyProxy(timeouts(Duration.ofSeconds(5), Duration.ofSeconds(5)),
					address -> address.getHostAddress().equals("127.0.0.1") || PublicAddress.isPublic(address));
		}
		catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	static InetAddress address(String literal) {
		try {
			return InetAddress.getByName(literal);
		}
		catch (IOException e) {
			throw new IllegalArgumentException(e);
		}
	}
}
