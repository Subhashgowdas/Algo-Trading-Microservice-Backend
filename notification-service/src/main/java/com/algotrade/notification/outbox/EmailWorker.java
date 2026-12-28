package com.algotrade.notification.outbox;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.algotrade.email.EmailMessage;
import com.algotrade.email.EmailRecipientRejectedException;
import com.algotrade.email.EmailSender;
import com.algotrade.email.template.EmailTemplates;
import com.algotrade.email.template.store.JdbcEmailTemplateStore;
import com.algotrade.email.template.store.StoredEmailTemplate;
import com.algotrade.notification.clients.Contacts;
import com.algotrade.notification.config.NotificationProperties;
import com.algotrade.notification.config.RepeatedJob;
import com.algotrade.notification.preferences.Preferences;
import com.algotrade.notification.preferences.UnsubscribeLinks;

/**
 * Sends the stored emails that are due. Whether one may go out (its template is on, its reader has not
 * turned it off, the address is not suppressed) and its address are looked up at that moment. An email a
 * mail provider took just before a crash may go out twice; none is ever lost.
 */
@Component
public class EmailWorker {

	private static final Logger log = LoggerFactory.getLogger(EmailWorker.class);

	private final Outbox outbox;
	private final Suppressions suppressions;
	private final Preferences preferences;
	private final UnsubscribeLinks links;
	private final Contacts contacts;
	private final JdbcEmailTemplateStore store;
	private final EmailTemplates templates;
	private final EmailSender sender;
	private final NotificationProperties.Outbox settings;
	private final RepeatedJob sending = new RepeatedJob("Sending emails");

	EmailWorker(Outbox outbox, Suppressions suppressions, Preferences preferences, UnsubscribeLinks links, Contacts contacts,
			JdbcEmailTemplateStore store, EmailTemplates templates, EmailSender sender, NotificationProperties properties) {
		this.outbox = outbox;
		this.suppressions = suppressions;
		this.preferences = preferences;
		this.links = links;
		this.contacts = contacts;
		this.store = store;
		this.templates = templates;
		this.sender = sender;
		this.settings = properties.outbox();
	}

	@Scheduled(fixedDelayString = "${app.outbox.check-every}")
	public void sendDue() {
		sending.round(() -> {
			outbox.requeueStuck(settings.stuckAfter());
			List<Email> due;
			do {
				due = outbox.claim(settings.batch());
				due.forEach(this::send);
			} while (due.size() == settings.batch());
		});
	}

	@Scheduled(cron = "0 15 4 * * *", zone = "${app.zone}")
	public void deleteOld() {
		int deleted = outbox.deleteOlderThan(settings.keepFor());
		if (deleted > 0) {
			log.info("Deleted {} emails older than {} days", deleted, settings.keepFor().toDays());
		}
	}

	private void send(Email email) {
		String address = null;
		try {
			Optional<StoredEmailTemplate> template = store.get(email.templateCode()).filter(StoredEmailTemplate::active);
			if (template.isEmpty()) {
				outbox.suppressed(email, null, "The template is switched off or was deleted");
				return;
			}
			boolean optional = template.get().category().optional();
			if (optional && !preferences.wants(email.userId(), email.templateCode())) {
				outbox.suppressed(email, null, "The user turned these emails off");
				return;
			}
			address = contacts.emailOf(email.userId()).orElse(null);
			if (address == null) {
				outbox.suppressed(email, null, "There is no active user with this id");
				return;
			}
			if (suppressions.has(address)) {
				outbox.suppressed(email, address, "The address is on the suppression list");
				return;
			}
			Optional<String> link = optional ? links.to(email.userId(), email.templateCode()) : Optional.empty();
			Map<String, Object> model = new HashMap<>(email.model());
			model.putAll(UnsubscribeLinks.model(link));
			String provider = sender.send(EmailMessage.of(address, templates.render(email.templateCode(), model),
					email.templateCode(), UnsubscribeLinks.headers(link)));
			outbox.sent(email, address, provider);
		} catch (EmailRecipientRejectedException e) {
			suppressions.add(address, "Refused by its mail server: " + e.getMessage());
			outbox.suppressed(email, address, "The address was refused: " + e.getMessage());
		} catch (IllegalArgumentException | IllegalStateException e) { // the template does not fit these values: trying again would not help
			log.error("Email {} ({}) cannot be made from its template: {}", email.id(), email.templateCode(), e.getMessage());
			outbox.failed(email, e.getMessage());
		} catch (RuntimeException e) { // the mail provider or auth-service
			tryLater(email, e);
		}
	}

	private void tryLater(Email email, RuntimeException why) {
		List<Duration> waits = settings.retryAfter();
		if (email.attempts() > waits.size()) {
			log.error("Email {} ({}) not sent after {} tries: {}", email.id(), email.templateCode(), email.attempts(), why.getMessage());
			outbox.failed(email, why.getMessage());
			return;
		}
		Duration wait = waits.get(email.attempts() - 1);
		log.warn("Email {} ({}) not sent, tried again in {}: {}", email.id(), email.templateCode(), wait, why.getMessage());
		outbox.retry(email, why.getMessage(), wait);
	}
}
