package com.algotrade.email.template;

/**
 * A stored template: {@code {{name}}} placeholders in each part.
 *
 * @param subject one line
 * @param html    HTML body
 * @param text    plain-text body; null = derived from the HTML when sending
 */
public record EmailTemplate(String subject, String html, String text) {}
