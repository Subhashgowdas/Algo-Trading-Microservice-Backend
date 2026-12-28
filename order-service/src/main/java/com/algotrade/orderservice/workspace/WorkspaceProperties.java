package com.algotrade.orderservice.workspace;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * {@code app.workspace.*}: how much of their screens a user may keep.
 *
 * @param maxDocuments of one kind
 * @param maxSize      of one document
 */
@ConfigurationProperties("app.workspace")
public record WorkspaceProperties(@DefaultValue("500") int maxDocuments, @DefaultValue("256KB") DataSize maxSize) {}
