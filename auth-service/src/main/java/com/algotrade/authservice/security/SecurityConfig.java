package com.algotrade.authservice.security;

import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import com.algotrade.authservice.service.jwt.JwtService;

/**
 * Two independent security chains:
 * <ol>
 *   <li>{@code /api/internal/**}: service-to-service only. Requires a service token from an
 *       allowed service; user tokens are refused. No CORS, since browsers never call it.</li>
 *   <li>Everything else: end-user API authenticated by access token.</li>
 * </ol>
 * The filters are created here rather than declared as beans so Spring Boot does not also
 * register them as plain servlet filters.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

	// Logout is public on purpose: it must work even after the access token has expired.
	private static final String[] PUBLIC_AUTH_ENDPOINTS = {
			"/api/auth/login", "/api/auth/register/**", "/api/auth/refresh", "/api/auth/logout",
			"/api/auth/forgot-password", "/api/auth/reset-password"
	};

	private final JwtService jwtService;

	@Value("${app.cors.allowed-origins:http://localhost:3000}")
	private String allowedOrigins;

	@Value("${app.internal.allowed-services:broker-service}")
	private Set<String> allowedServices;

	public SecurityConfig(JwtService jwtService) {
		this.jwtService = jwtService;
	}

	@Bean
	@Order(1)
	public SecurityFilterChain internalApiSecurityFilterChain(HttpSecurity http) throws Exception {
		http
		.securityMatcher("/api/internal/**")
		.csrf(AbstractHttpConfigurer::disable)
		.cors(AbstractHttpConfigurer::disable)
		.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
		.authorizeHttpRequests(auth -> auth.anyRequest().hasRole("INTERNAL"))
		.exceptionHandling(ex -> ex
				.authenticationEntryPoint(SecurityErrorResponder.unauthorized())
				.accessDeniedHandler(SecurityErrorResponder.forbidden()))
		.addFilterBefore(new InternalServiceTokenFilter(jwtService, allowedServices),
				UsernamePasswordAuthenticationFilter.class);

		return http.build();
	}

	@Bean
	@Order(2)
	public SecurityFilterChain apiSecurityFilterChain(HttpSecurity http) throws Exception {
		http
		.cors(cors -> cors.configurationSource(corsConfigurationSource()))
		.csrf(AbstractHttpConfigurer::disable)
		.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
		.authorizeHttpRequests(auth -> auth
				.requestMatchers(PUBLIC_AUTH_ENDPOINTS).permitAll()
				.anyRequest().authenticated())
		.exceptionHandling(ex -> ex
				.authenticationEntryPoint(SecurityErrorResponder.unauthorized())
				.accessDeniedHandler(SecurityErrorResponder.forbidden()))
		.addFilterBefore(new JwtAuthenticationFilter(jwtService), UsernamePasswordAuthenticationFilter.class);

		return http.build();
	}

	@Bean
	public CorsConfigurationSource corsConfigurationSource() {
		CorsConfiguration configuration = new CorsConfiguration();
		configuration.setAllowedOrigins(List.of(allowedOrigins.split(",")));
		configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
		configuration.setAllowedHeaders(List.of("Authorization", "Content-Type"));
		configuration.setExposedHeaders(List.of("Authorization"));
		configuration.setAllowCredentials(true);
		configuration.setMaxAge(3600L);

		UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
		source.registerCorsConfiguration("/**", configuration);
		return source;
	}
}
