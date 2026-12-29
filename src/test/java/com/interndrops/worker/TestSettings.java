package com.interndrops.worker;

import java.io.IOException;
import java.net.InetAddress;

final class TestSettings {

	private TestSettings() {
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
