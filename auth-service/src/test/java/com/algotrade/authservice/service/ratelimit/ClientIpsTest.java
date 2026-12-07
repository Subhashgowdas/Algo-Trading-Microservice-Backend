package com.algotrade.authservice.service.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class ClientIpsTest {

	@ParameterizedTest
	@CsvSource({
			"203.0.113.7,                 203.0.113.7",
			"203.000.113.007,             203.0.113.7",
			"::ffff:203.0.113.7,          203.0.113.7",
			"127.0.0.1,                   loopback",
			"127.1.2.3,                   loopback",
			"::1,                         loopback",
			"0:0:0:0:0:0:0:1,             loopback",
			"[::1],                       loopback",
			"2001:db8:1:2::5,             v6-20010db800010002",
			"2001:db8:1:2:ffff:eeee:dddd:cccc, v6-20010db800010002",
			"2001:DB8:1:2::5,             v6-20010db800010002",
			"fe80::1%eth0,                v6-fe80000000000000",
	})
	void normalisesAddresses(String remoteAddr, String expected) {
		assertThat(ClientIps.key(remoteAddr)).isEqualTo(expected);
	}

	@ParameterizedTest
	@ValueSource(strings = { "256.1.1.1", "example.com", "localhost", "1.2.3", "2001:db8::zz", "not an ip" })
	void anythingElseIsUnknownAndNeverLookedUp(String remoteAddr) {
		assertThat(ClientIps.key(remoteAddr)).isEqualTo("unknown");
	}

	@ParameterizedTest
	@NullAndEmptySource
	void missingIsUnknown(String remoteAddr) {
		assertThat(ClientIps.key(remoteAddr)).isEqualTo("unknown");
	}

	@ParameterizedTest
	@ValueSource(strings = { "203.0.113.7", "::1", "2001:db8:1:2::5" })
	void keysNeverContainColons(String remoteAddr) {
		assertThat(ClientIps.key(remoteAddr)).doesNotContain(":");
	}
}
