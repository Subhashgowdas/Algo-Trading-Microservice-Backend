package com.algotrade.notification.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.algotrade.notification.NotificationTest;
import com.algotrade.notification.Tokens;

/** The admin APIs on the real tables: templates (from the shared email module), emails and suppressions. */
class AdminApiTest extends NotificationTest {

	private static final String TEMPLATES = "/api/admin/email-templates";

	@Autowired private Outbox outbox;
	@Autowired private EmailWorker worker;

	@Test
	void onlyAdminsGetIn() throws Exception {
		mvc.perform(get(TEMPLATES)).andExpect(status().isUnauthorized());
		mvc.perform(get(TEMPLATES).header("Authorization", Tokens.bearer("profile broker:trade"))).andExpect(status().isForbidden());
		mvc.perform(get("/api/admin/emails").header("Authorization", Tokens.bearer("profile"))).andExpect(status().isForbidden());
	}

	@Test
	void theDeliveredTemplatesAreBuiltInAndSayWhatTheyMayUse() throws Exception {
		admin(get(TEMPLATES)).andExpect(status().isOk())
				.andExpect(jsonPath("$[*].code").value(contains("GTT_ALERT", "PRICE_ALERT", "DAILY_AUDIT", "WEEKLY_AUDIT")))
				.andExpect(jsonPath("$[2].builtIn").value(true))
				.andExpect(jsonPath("$[2].names").value(hasItem("taxesShare")));
		admin(delete(TEMPLATES + "/DAILY_AUDIT")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TEMPLATE_IN_USE"));
	}

	@Test
	void anEditIsCheckedAgainstRealValuesAndUsedAtOnce() throws Exception {
		outbox.add("k1", 7, "GTT_ALERT", Map.of("side", "Live", "title", "GTT triggered", "instrument", "NSE:INFY"));

		admin(put(TEMPLATES + "/GTT_ALERT"), change(1, "{{nothing}}")).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("TEMPLATE_INVALID")).andExpect(jsonPath("$.detail").value(containsString("nothing")));
		admin(put(TEMPLATES + "/GTT_ALERT"), change(1, "Own words: {{title}}")).andExpect(status().isOk())
				.andExpect(jsonPath("$.summary.version").value(2)).andExpect(jsonPath("$.summary.updatedBy").value("7"));
		admin(put(TEMPLATES + "/GTT_ALERT"), change(1, "Too late")).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("TEMPLATE_CHANGED"));

		worker.sendDue();
		assertThat(mail.received.getFirst().subject()).isEqualTo("Own words: GTT triggered");
	}

	@Test
	void aNewTemplateIsCreatedPreviewedTestedAndDeleted() throws Exception {
		admin(post(TEMPLATES), "{\"code\":\"OWN_NOTE\",\"content\":" + content("Note for {{name}}") + "}").andExpect(status().isCreated());
		admin(post(TEMPLATES), "{\"code\":\"OWN_NOTE\",\"content\":" + content("Again") + "}").andExpect(status().isConflict());
		admin(post(TEMPLATES + "/preview"), "{\"subject\":\"Hi {{name}}\",\"html\":\"<p>{{name}}</p>\",\"model\":{\"name\":\"A & B\"}}")
				.andExpect(status().isOk()).andExpect(jsonPath("$.html").value("<p>A &amp; B</p>"));
		admin(post(TEMPLATES + "/OWN_NOTE/test"), "{\"to\":\"me@example.com\",\"model\":{\"name\":\"me\"}}").andExpect(status().isOk());
		assertThat(mail.received.getFirst().to()).isEqualTo("me@example.com");
		admin(delete(TEMPLATES + "/OWN_NOTE")).andExpect(status().isNoContent());
		admin(get(TEMPLATES + "/OWN_NOTE")).andExpect(status().isNotFound());
	}

	@Test
	void emailsAreListedAndSentAgain() throws Exception {
		outbox.add("k1", 7, "GTT_ALERT", Map.of("side", "Live"));
		outbox.add("k2", 8, "DAILY_AUDIT", Map.of());
		worker.sendDue();

		admin(get("/api/admin/emails?status=FAILED&userId=7")).andExpect(status().isOk()).andExpect(jsonPath("$").value(hasSize(1)))
				.andExpect(jsonPath("$[0].templateCode").value("GTT_ALERT")).andExpect(jsonPath("$[0].model.side").value("Live"));
		admin(get("/api/admin/emails?limit=1000")).andExpect(status().isBadRequest());
		long id = outbox.list(null, 7L, null, null, 1).getFirst().id();
		admin(post("/api/admin/emails/" + id + "/resend")).andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("QUEUED"));
		admin(post("/api/admin/emails/" + id + "/resend")).andExpect(status().isConflict());
		admin(post("/api/admin/emails/999999/resend")).andExpect(status().isNotFound());
	}

	@Test
	void anAddressIsSuppressedAndAllowedAgain() throws Exception {
		admin(post("/api/admin/email-suppressions"), "{\"address\":\"Old@Example.com\",\"reason\":\"asked to\"}").andExpect(status().isNoContent());
		admin(post("/api/admin/email-suppressions"), "{\"address\":\"not one\",\"reason\":\"x\"}").andExpect(status().isBadRequest());
		admin(get("/api/admin/email-suppressions")).andExpect(jsonPath("$[0].address").value("old@example.com"));
		admin(delete("/api/admin/email-suppressions/old@example.com")).andExpect(status().isNoContent());
		admin(delete("/api/admin/email-suppressions/old@example.com")).andExpect(status().isNotFound());
	}

	private ResultActions admin(MockHttpServletRequestBuilder request) throws Exception {
		return mvc.perform(request.header("Authorization", Tokens.bearer("notifications:manage")));
	}

	private ResultActions admin(MockHttpServletRequestBuilder request, String body) throws Exception {
		return admin(request.contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private static String change(int version, String subject) {
		return "{\"version\":" + version + ",\"content\":" + content(subject) + "}";
	}

	private static String content(String subject) {
		return "{\"category\":\"ALERT\",\"description\":\"d\",\"subject\":\"" + subject + "\",\"html\":\"<p>x</p>\",\"active\":true}";
	}
}
