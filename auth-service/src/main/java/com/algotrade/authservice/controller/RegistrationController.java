package com.algotrade.authservice.controller;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.authservice.auth.config.OtpProperties;
import com.algotrade.authservice.dto.CodeSentResponse;
import com.algotrade.authservice.dto.EmailRequest;
import com.algotrade.authservice.dto.LoginResponse;
import com.algotrade.authservice.dto.RegisterCompleteRequest;
import com.algotrade.authservice.dto.RegisterInitiateRequest;
import com.algotrade.authservice.dto.RoleAdminDtos.SignupRoleView;
import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.service.access.AccessService;
import com.algotrade.authservice.service.ratelimit.AbuseProtectionService;
import com.algotrade.authservice.service.registration.RegistrationService;
import com.algotrade.authservice.service.signin.SignInService;
import com.algotrade.authservice.service.token.ClientInfo;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

/**
 * Sign-up: is the email new ({@code /check}), the form ({@code /initiate}), more codes ({@code /resend}), the email
 * code ({@code /complete}). Completing answers like a login: usually {@code next: 2fa-setup}.
 */
@RestController
@RequestMapping("/api/auth/register")
public class RegistrationController {

	private final RegistrationService registration;
	private final SignInService signIn;
	private final LoginResponses responses;
	private final AbuseProtectionService abuseProtection;
	private final OtpProperties otpProperties;
	private final AccessService access;

	public RegistrationController(RegistrationService registration, SignInService signIn, LoginResponses responses,
			AbuseProtectionService abuseProtection, OtpProperties otpProperties, AccessService access) {
		this.registration = registration;
		this.signIn = signIn;
		this.responses = responses;
		this.abuseProtection = abuseProtection;
		this.otpProperties = otpProperties;
		this.access = access;
	}

	/** Roles a new user may pick on the sign-up page; never an admin role. */
	@GetMapping("/roles")
	public List<SignupRoleView> signupRoles() {
		return access.signupRoles();
	}

	/** 204: the email can sign up. 409 EMAIL_ALREADY_REGISTERED: it has an account, to be signed in to. */
	@PostMapping("/check")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void check(@Valid @RequestBody EmailRequest request, HttpServletRequest httpRequest) {
		abuseProtection.checkCodeEndpointAllowed(httpRequest.getRemoteAddr());
		registration.requireNew(request.email());
	}

	/** Sends the code. 409 EMAIL_ALREADY_REGISTERED as in {@link #check}; nothing is sent then. */
	@PostMapping("/initiate")
	public CodeSentResponse initiate(@Valid @RequestBody RegisterInitiateRequest request,
			HttpServletRequest httpRequest) {
		abuseProtection.checkCodeEndpointAllowed(httpRequest.getRemoteAddr());
		registration.start(request.email(), request.password(), request.role(), request.marketingOptIn());
		return codeSent();
	}

	@PostMapping("/resend")
	public CodeSentResponse resend(@Valid @RequestBody EmailRequest request, HttpServletRequest httpRequest) {
		abuseProtection.checkCodeEndpointAllowed(httpRequest.getRemoteAddr());
		registration.resend(request.email());
		return codeSent();
	}

	@PostMapping("/complete")
	public ResponseEntity<LoginResponse> complete(@Valid @RequestBody RegisterCompleteRequest request,
			HttpServletRequest httpRequest, HttpServletResponse response) {
		abuseProtection.checkCodeEndpointAllowed(httpRequest.getRemoteAddr());
		User user = registration.complete(request.email(), request.otp(), ClientInfo.of(httpRequest));
		return responses.of(signIn.afterPassword(user, null), httpRequest, response);
	}

	private CodeSentResponse codeSent() {
		return new CodeSentResponse("If the address can receive email, a code is on its way.",
				System.currentTimeMillis() + otpProperties.getTtlSeconds() * 1000L,
				otpProperties.getResendDelaySeconds());
	}
}
