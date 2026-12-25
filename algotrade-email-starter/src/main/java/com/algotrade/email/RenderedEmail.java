package com.algotrade.email;

/** A template filled with values: ready to send. {@code text} may be null (derived from the HTML). */
public record RenderedEmail(String subject, String html, String text) {}
