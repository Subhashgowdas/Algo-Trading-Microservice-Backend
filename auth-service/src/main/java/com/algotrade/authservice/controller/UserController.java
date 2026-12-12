package com.algotrade.authservice.controller;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.algotrade.authservice.dto.UserProfileResponse;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.security.AuthenticatedUser;

@RestController
@RequestMapping("/api/users")
public class UserController {

	private final UserRepository userRepository;

	public UserController(UserRepository userRepository) {
		this.userRepository = userRepository;
	}

	/** The caller's own account. 401 if it was blocked or deleted after the token was issued. */
	@GetMapping("/me")
	public UserProfileResponse me(@AuthenticationPrincipal AuthenticatedUser caller) {
		return userRepository.findById(caller.userId())
				.map(user -> new UserProfileResponse(user.getEmail(), user.getRole(), user.getCreatedAt()))
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Account is no longer active"));
	}
}
