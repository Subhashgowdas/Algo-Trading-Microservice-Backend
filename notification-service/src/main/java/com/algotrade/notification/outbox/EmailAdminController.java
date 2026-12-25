package com.algotrade.notification.outbox;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.algotrade.notification.outbox.Email.Status;
import com.algotrade.notification.outbox.Suppressions.Suppression;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** For admins: the emails sent, waiting and failed, sending one again, and the addresses nothing is sent to. */
@RestController
@RequestMapping("/api/admin")
public class EmailAdminController {

	public record NewSuppression(@NotBlank @jakarta.validation.constraints.Email @Size(max = 320) String address,
			@NotBlank @Size(max = 300) String reason) {}

	private final Outbox outbox;
	private final Suppressions suppressions;

	EmailAdminController(Outbox outbox, Suppressions suppressions) {
		this.outbox = outbox;
		this.suppressions = suppressions;
	}

	/** The newest first; the next page is asked for with {@code before}= the last id of this one. */
	@GetMapping("/emails")
	public List<Email> emails(@RequestParam(required = false) Status status, @RequestParam(required = false) Long userId,
			@RequestParam(required = false) String template, @RequestParam(required = false) Long before,
			@RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
		return outbox.list(status, userId, template, before, limit);
	}

	@GetMapping("/emails/{id}")
	public Email email(@PathVariable long id) {
		return outbox.get(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No email " + id));
	}

	/** Made again from its template as it is now, with the same values. */
	@PostMapping("/emails/{id}/resend")
	@ResponseStatus(HttpStatus.ACCEPTED)
	public Email resend(@PathVariable long id) {
		email(id);
		if (!outbox.resend(id)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "This email is waiting to be sent already");
		}
		return email(id);
	}

	@GetMapping("/email-suppressions")
	public List<Suppression> suppressions() {
		return suppressions.all();
	}

	@PostMapping("/email-suppressions")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void suppress(@Valid @RequestBody NewSuppression body) {
		suppressions.add(body.address(), body.reason());
	}

	@DeleteMapping("/email-suppressions/{address}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void allow(@PathVariable String address) {
		if (!suppressions.remove(address)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not on the list: " + address);
		}
	}
}
