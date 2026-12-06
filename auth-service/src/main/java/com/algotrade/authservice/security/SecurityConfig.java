package com.algotrade.authservice.security;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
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
 * End-user API security: stateless, authenticated by access token.
 * <p>
 * The JWT filter is created here rather than declared as a bean so Spring Boot does not also
 * register it as a plain servlet filter.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

	// Logout is public on purpose: it must work even after the access token has expired.
	private static final String[] PUBLIC_AUTH_ENDPOINTS = {
			"/api/auth/login", "/api/auth/register/**", "/api/auth/refresh", "/api/auth/logout",
			"/api/auth/forgot-password", "/api/auth/reset-password"
	};

	// Load balancer and container health checks; reports status only, no details.
	private static final String[] HEALTH_ENDPOINTS = { "/actuator/health", "/actuator/health/**" };

	private final JwtService jwtService;

	@Value("${app.cors.allowed-origins:http://localhost:3000}")
	private String allowedOrigins;

	public SecurityConfig(JwtService jwtService) {
		this.jwtService = jwtService;
	}

	@Bean
	public SecurityFilterChain apiSecurityFilterChain(HttpSecurity http) throws Exception {
		http
		.cors(cors -> cors.configurationSource(corsConfigurationSource()))
		.csrf(AbstractHttpConfigurer::disable)
		.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
		.authorizeHttpRequests(auth -> auth
				.requestMatchers(PUBLIC_AUTH_ENDPOINTS).permitAll()
				.requestMatchers(HEALTH_ENDPOINTS).permitAll()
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
