package com.interndrops.worker;

import java.net.InetAddress;

final class PublicAddress {

	private PublicAddress() {
	}

	static boolean isPublic(InetAddress address) {
		if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
				|| address.isSiteLocalAddress() || address.isMulticastAddress()) {
			return false;
		}
		byte[] bytes = address.getAddress();
		int first = bytes[0] & 0xff;
		int second = bytes[1] & 0xff;
		int third = bytes[2] & 0xff;
		if (bytes.length == 4) {
			return !(first == 0
					|| first == 100 && second >= 64 && second < 128 // carrier-grade NAT
					|| first == 192 && second == 0 && third == 0 // protocol assignments
					|| first == 198 && (second == 18 || second == 19) // benchmarking
					|| first >= 240);
		}
		boolean globalUnicast = first >= 0x20 && first < 0x40;
		// 6to4 and Teredo carry an IPv4 address inside, which could be an internal one.
		boolean sixToFour = first == 0x20 && second == 0x02;
		boolean teredo = first == 0x20 && second == 0x01 && third == 0 && bytes[3] == 0;
		return globalUnicast && !sixToFour && !teredo;
	}
}
