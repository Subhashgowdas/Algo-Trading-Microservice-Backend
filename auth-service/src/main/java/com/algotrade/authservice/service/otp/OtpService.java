package com.algotrade.authservice.service.otp;

public interface OtpService {

	void sendOtp(String email);

	boolean verifyOtp(String email, String otp);

	/** Counts a registration send without sending (a resend with no sign-up pending). */
	void throttleRegistrationSend(String email);

	void sendResetToken(String email);

	boolean verifyResetToken(String email, String token);

	/** Counts a reset send without sending (an email with no account), so both look the same. */
	void throttleResetSend(String email);
}
