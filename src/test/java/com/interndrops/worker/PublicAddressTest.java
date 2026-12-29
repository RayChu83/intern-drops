package com.interndrops.worker;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PublicAddressTest {

	@ParameterizedTest
	@ValueSource(strings = { "0.0.0.0", "0.1.2.3", "10.0.0.1", "100.64.0.1", "100.127.255.255", "127.0.0.1",
			"127.9.9.9", "169.254.169.254", "172.16.0.1", "172.31.255.255", "192.0.0.1", "192.168.1.1", "198.18.0.1",
			"198.19.255.255", "224.0.0.1", "240.0.0.1", "255.255.255.255", "::", "::1", "::ffff:10.0.0.1",
			"64:ff9b::a00:1", "fc00::1", "fd12::1", "fe80::1", "ff02::1", "2002:a00:1::", "2001:0:1::" })
	void refusesInternalAddresses(String address) {
		assertThat(PublicAddress.isPublic(TestSettings.address(address))).isFalse();
	}

	@ParameterizedTest
	@ValueSource(strings = { "1.1.1.1", "100.63.255.255", "100.128.0.1", "172.32.0.1", "192.0.1.1", "198.17.0.1",
			"198.20.0.1", "223.255.255.255", "2606:4700::1111", "2001:4860:4860::8888", "2003::1" })
	void allowsPublicAddresses(String address) {
		assertThat(PublicAddress.isPublic(TestSettings.address(address))).isTrue();
	}
}
