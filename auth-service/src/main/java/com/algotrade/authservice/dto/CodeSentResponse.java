package com.algotrade.authservice.dto;

/**
 * A code request was accepted. The same for every email, whether or not it has an account.
 *
 * @param otpExpiryTimestamp    epoch milliseconds when a code sent now stops working
 * @param resendCooldownSeconds how long the screen waits before offering "Resend code"
 */
public record CodeSentResponse(String message, long otpExpiryTimestamp, long resendCooldownSeconds) {}
