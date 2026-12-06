package com.algotrade.authservice.service.email;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MockEmailServiceTest {

	@Test
	void htmlBodyBecomesOneLineOfVisibleText() {
		String html = """
				<html><head><style>h1 { color: red; }</style></head>
				<body>
				  <p>Your code is</p>
				  <h1>149785</h1>
				  <p>Valid for 5 minutes &amp; one use.</p>
				</body></html>
				""";

		assertThat(MockEmailService.toPlainText(html))
				.isEqualTo("Your code is 149785 Valid for 5 minutes & one use.");
	}

	@Test
	void nullBodyIsEmpty() {
		assertThat(MockEmailService.toPlainText(null)).isEmpty();
	}
}
