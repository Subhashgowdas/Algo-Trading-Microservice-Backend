package com.algotrade.broker_service.security.config;

import java.io.IOException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfigurationSource;

import com.algotrade.broker_service.exception.BrokerExceptionHandler.ApiErrorResponse;
import com.algotrade.broker_service.security.JwtAuthenticationFilter;

import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.ObjectMapper;

/**
 * Stateless API security: every request needs a valid user access token, except health checks.
 * <ul>
 *   <li>No or invalid token: 401, so the client knows to refresh or log in again.</li>
 *   <li>Valid token, not allowed: 403.</li>
 * </ul>
 * CSRF is off because authentication is a Bearer header, never a cookie.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

	// Load balancer and container health checks; reports status only, no details.
	private static final String[] HEALTH_ENDPOINTS = { "/actuator/health", "/actuator/health/**" };

	private final CorsConfigurationSource corsConfigurationSource;
	private final ObjectMapper objectMapper;
	private final Resource publicKey;
	private final String issuer;

	public SecurityConfig(CorsConfigurationSource corsConfigurationSource, ObjectMapper objectMapper,
			@Value("${app.jwt.public-key-path}") Resource publicKey,
			@Value("${app.jwt.issuer}") String issuer) {
		this.corsConfigurationSource = corsConfigurationSource;
		this.objectMapper = objectMapper;
		this.publicKey = publicKey;
		this.issuer = issuer;
	}

	@Bean
	public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
		http
		.cors(cors -> cors.configurationSource(corsConfigurationSource))
		.csrf(AbstractHttpConfigurer::disable)
		.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
		.authorizeHttpRequests(auth -> auth
				.requestMatchers(HEALTH_ENDPOINTS).permitAll()
				.anyRequest().authenticated())
		.exceptionHandling(ex -> ex
				.authenticationEntryPoint((request, response, e) ->
						writeError(response, HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "Authentication required"))
				.accessDeniedHandler((request, response, e) ->
						writeError(response, HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Access denied")))
		.addFilterBefore(new JwtAuthenticationFilter(JwtAuthenticationFilter.loadPublicKey(publicKey), issuer),
				UsernamePasswordAuthenticationFilter.class);

		return http.build();
	}

	private void writeError(HttpServletResponse response, HttpStatus status, String code, String message)
			throws IOException {
		response.setStatus(status.value());
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		objectMapper.writeValue(response.getOutputStream(), new ApiErrorResponse(
				System.currentTimeMillis(), status.value(), code, "AUTH", null, null, message, null));
	}
}
