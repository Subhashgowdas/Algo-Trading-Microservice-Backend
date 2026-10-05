package com.algotrade.broker_service.entiry;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.fasterxml.jackson.databind.JsonNode;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "broker_metadata")
public class BrokerMetadata extends BaseEntity{
	
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long brokerId;
	
	@NotBlank
	@Size(max = 50)
	@Column(name = "broker_code", length = 50, unique = true, nullable = false, updatable = false)
	private String brokerCode;
	
	@NotBlank
	@Size(max = 100)
	@Column(name = "display_name", length = 100, nullable = false)
	private String displayName;
	
	@NotBlank
	@Column(name = "base_url", length = 255, nullable = false)
	private String baseUrl;
	
	@NotBlank
	@Column(name = "auth_url", length = 255, nullable = false)
	private String authUrl;
	
	@NotBlank
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "endpoints", columnDefinition = "jsonb", nullable = false)
	private JsonNode endpoints;
	
	@NotBlank
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "capabilities", columnDefinition = "jsonb", nullable = false)
	private JsonNode capabilities;
	
	@NotBlank
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "dictionary", columnDefinition = "jsonb", nullable = false)
	private JsonNode dictionary;
	
	@NotBlank
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "field_rules", columnDefinition = "jsonb", nullable = false)
	private JsonNode fieldRules;
	
	@NotBlank
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "rate_limits", columnDefinition = "jsonb", nullable = false)
	private JsonNode rateLimits;	
	
}
