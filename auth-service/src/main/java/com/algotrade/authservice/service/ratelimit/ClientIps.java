package com.algotrade.authservice.service.ratelimit;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * Turns a client address ({@code request.getRemoteAddr()}) into the part of a rate-limit key that
 * names the client. The result never contains {@code :}, so keys stay flat in Redis tools.
 * <ul>
 *   <li>IPv4 → the address, e.g. {@code 203.0.113.7}</li>
 *   <li>IPv4-mapped IPv6 ({@code ::ffff:203.0.113.7}) → the same IPv4 key</li>
 *   <li>any loopback ({@code 127.x.x.x}, {@code ::1}) → {@code loopback}, one counter for this machine</li>
 *   <li>other IPv6 → its /64 network, e.g. {@code v6-20010db800010002}: one subscriber usually owns a
 *       whole /64, so counting single IPv6 addresses would let one client rotate through billions</li>
 *   <li>anything else → {@code unknown}</li>
 * </ul>
 * No DNS lookups: only IP literals are parsed.
 */
public final class ClientIps {

	static final String LOOPBACK = "loopback";
	static final String UNKNOWN = "unknown";

	private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
	private static final Pattern IPV6 = Pattern.compile("[0-9A-Fa-f:.]+");

	private ClientIps() {
	}

	public static String key(String remoteAddr) {
		if (remoteAddr == null || remoteAddr.isBlank()) {
			return UNKNOWN;
		}
		String address = remoteAddr.strip();
		if (address.startsWith("[") && address.endsWith("]")) {
			address = address.substring(1, address.length() - 1);
		}
		int zone = address.indexOf('%');
		if (zone >= 0) {
			address = address.substring(0, zone);
		}

		if (IPV4.matcher(address).matches()) {
			return ipv4Key(address);
		}
		if (address.indexOf(':') >= 0 && IPV6.matcher(address).matches()) {
			return ipv6Key(address);
		}
		return UNKNOWN;
	}

	private static String ipv4Key(String address) {
		String[] parts = address.split("\\.");
		int[] octets = new int[4];
		for (int i = 0; i < 4; i++) {
			octets[i] = Integer.parseInt(parts[i]);
			if (octets[i] > 255) {
				return UNKNOWN;
			}
		}
		if (octets[0] == 127) {
			return LOOPBACK;
		}
		return octets[0] + "." + octets[1] + "." + octets[2] + "." + octets[3]; // drops leading zeros
	}

	private static String ipv6Key(String address) {
		InetAddress ip;
		try {
			// Contains ':' so Java parses it as an IPv6 literal and never resolves it as a host name.
			ip = InetAddress.getByName(address);
		} catch (UnknownHostException ex) {
			return UNKNOWN;
		}
		if (ip instanceof Inet4Address) { // IPv4-mapped
			return ipv4Key(ip.getHostAddress());
		}
		if (ip.isLoopbackAddress()) {
			return LOOPBACK;
		}
		return "v6-" + HexFormat.of().formatHex(ip.getAddress(), 0, 8);
	}
}
