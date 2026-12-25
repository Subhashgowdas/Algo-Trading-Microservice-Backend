package com.algotrade.notification.preferences;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import com.algotrade.notification.NotificationTest;
import com.algotrade.notification.Tokens;
import com.algotrade.notification.outbox.EmailWorker;
import com.algotrade.notification.outbox.Outbox;

/** A user's choice of emails, signed in and from the link in an email. */
class PreferencesTest extends NotificationTest {

	private static final Map<String, Object> MODEL = Map.of("side", "Live", "paper", false, "title", "GTT triggered", "instrument",
			"NSE:INFY", "broker", "Zerodha", "direction", "Long", "quantity", 10, "planId", 12, "events", List.of());

	@Autowired private Outbox outbox;
	@Autowired private EmailWorker worker;

	@Test
	void aUserTurnsAKindOfEmailOffAndOn() throws Exception {
		choose(false);
		mvc.perform(get("/api/notifications/preferences").header("Authorization", Tokens.bearer("profile"))).andExpect(status().isOk())
				.andExpect(jsonPath("$[0].code").value("GTT_ALERT")).andExpect(jsonPath("$[0].enabled").value(false))
				.andExpect(jsonPath("$[1].enabled").value(true));
		outbox.add("k1", 7, "GTT_ALERT", MODEL);
		worker.sendDue();
		assertThat(mail.received).isEmpty();

		choose(true);
		outbox.add("k2", 7, "GTT_ALERT", MODEL);
		worker.sendDue();
		assertThat(mail.received).hasSize(1);

		mvc.perform(put("/api/notifications/preferences/NOPE").header("Authorization", Tokens.bearer("profile"))
				.contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}")).andExpect(status().isNotFound());
		mvc.perform(get("/api/notifications/preferences")).andExpect(status().isUnauthorized());
	}

	@Test
	void theLinkInAnEmailTurnsItsKindOffOnlyWhenConfirmed() throws Exception {
		outbox.add("k1", 7, "GTT_ALERT", MODEL);
		worker.sendDue();
		String header = mail.received.getFirst().headers().get("List-Unsubscribe");
		URI link = URI.create(header.substring(1, header.length() - 1));
		assertThat(link.toString()).startsWith("https://api.example.com/api/notifications/unsubscribe?user=7&kind=GTT_ALERT&signature=");
		assertThat(mail.received.getFirst().html()).contains("Stop these emails");
		String path = link.getPath() + "?" + link.getQuery();

		mvc.perform(get(path)).andExpect(status().isOk()).andExpect(content().string(containsString("A GTT fired")));
		assertThat(jdbc.sql("SELECT count(*) FROM email_preferences").query(Integer.class).single()).isZero(); // opening it changes nothing

		mvc.perform(post(path.replace("user=7", "user=8"))).andExpect(status().isBadRequest());
		mvc.perform(post(path).contentType(MediaType.APPLICATION_FORM_URLENCODED).content("List-Unsubscribe=One-Click"))
				.andExpect(status().isOk());
		assertThat(jdbc.sql("SELECT user_id || template_code || enabled FROM email_preferences").query(String.class).list())
				.containsExactly("7GTT_ALERTfalse");
	}

	private void choose(boolean enabled) throws Exception {
		mvc.perform(put("/api/notifications/preferences/GTT_ALERT").header("Authorization", Tokens.bearer("profile"))
				.contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":" + enabled + "}"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(enabled));
	}
}
