package com.algotrade.authservice.controller;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.security.internal.InternalApiFilter;

/**
 * Where to reach a user, for notification-service, which keeps no address book of its own. Behind the
 * service key ({@link InternalApiFilter}), never from a browser. 204: there is no such active user (a 404 would
 * also be the answer of an internal API that is switched off).
 */
@RestController
@RequestMapping("/internal/v1/users")
public class InternalUsersController {

	public record ContactView(long userId, String email) {}

	private final UserRepository users;

	public InternalUsersController(UserRepository users) {
		this.users = users;
	}

	@GetMapping("/{userId}/contact")
	@Transactional(readOnly = true)
	public ResponseEntity<ContactView> contact(@PathVariable long userId) {
		return users.findById(userId).map(user -> ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(new ContactView(user.getId(), user.getEmail()))).orElseGet(() -> ResponseEntity.noContent().build());
	}
}
