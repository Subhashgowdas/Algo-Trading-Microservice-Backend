package com.algotrade.security;

import java.util.List;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import com.algotrade.security.token.AccessTokenAuthenticationConverter;
import com.algotrade.security.token.AccessTokenDecoders;
import com.algotrade.security.web.CommonExceptionHandler;
import com.algotrade.security.web.OutageExceptionHandler;
import com.algotrade.security.web.ProblemDetailSecurityHandlers;
import com.algotrade.security.web.RequestIdFilter;

import tools.jackson.databind.json.JsonMapper;

/**
 * Security for an AlgoTrade service, from {@code algotrade.security.*} properties:
 * <ul>
 *   <li>stateless; every request needs a valid access token except health checks and the
 *       configured public paths; a service adds scope rules with {@link AuthorizationRules} beans</li>
 *   <li>tokens checked locally against auth-service's published keys ({@link AccessTokenDecoders});
 *       the principal is an {@link AuthenticatedUser}</li>
 *   <li>problem+json for 401, 403 and every MVC error; a request id on every response</li>
 *   <li>CORS from {@code algotrade.security.cors.allowed-origins}</li>
 * </ul>
 * Runs before Spring Boot's security auto-configuration, whose defaults then back off.
 */
@AutoConfiguration(beforeName = {
		"org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration",
		"org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration",
		"org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration",
		"org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration",
		"org.springframework.boot.security.oauth2.server.resource.autoconfigure.web.OAuth2ResourceServerWebSecurityAutoConfiguration" })
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(AlgoTradeSecurityProperties.class)
@EnableWebSecurity
public class AlgoTradeSecurityAutoConfiguration {

	/** Load balancer and container health checks: status only, no details. */
	/** Bean name of the CORS rules; a service may replace them by declaring a bean with this name. */
	public static final String CORS_SOURCE = "corsConfigurationSource";

	static final String[] ALWAYS_PUBLIC = { "/actuator/health", "/actuator/health/**", "/error" };

	@Bean
	@ConditionalOnMissingBean
	JwtDecoder jwtDecoder(AlgoTradeSecurityProperties properties) {
		return AccessTokenDecoders.fromJwkSetUri(properties.getJwt());
	}

	@Bean
	@ConditionalOnMissingBean
	AccessTokenAuthenticationConverter accessTokenAuthenticationConverter() {
		return new AccessTokenAuthenticationConverter();
	}

	@Bean
	@ConditionalOnMissingBean
	ProblemDetailSecurityHandlers problemDetailSecurityHandlers(ObjectProvider<JsonMapper> jsonMapper) {
		return new ProblemDetailSecurityHandlers(jsonMapper.getIfAvailable(JsonMapper::new));
	}

	@Bean
	@ConditionalOnMissingBean(SecurityFilterChain.class)
	SecurityFilterChain algoTradeSecurityFilterChain(HttpSecurity http, AlgoTradeSecurityProperties properties,
			JwtDecoder jwtDecoder, AccessTokenAuthenticationConverter converter,
			ProblemDetailSecurityHandlers handlers, ObjectProvider<AuthorizationRules> serviceRules,
			@Qualifier(CORS_SOURCE) CorsConfigurationSource corsConfigurationSource) throws Exception {
		List<String> publicPaths = properties.getPublicPaths();
		http
			.cors(cors -> cors.configurationSource(corsConfigurationSource))
			// Bearer tokens in a header, never cookies: no CSRF exposure, no server session.
			.csrf(AbstractHttpConfigurer::disable)
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.requestCache(AbstractHttpConfigurer::disable)
			.formLogin(AbstractHttpConfigurer::disable)
			.httpBasic(AbstractHttpConfigurer::disable)
			.logout(AbstractHttpConfigurer::disable)
			.authorizeHttpRequests(rules -> {
				rules.requestMatchers(ALWAYS_PUBLIC).permitAll();
				if (!publicPaths.isEmpty()) {
					rules.requestMatchers(publicPaths.toArray(String[]::new)).permitAll();
				}
				serviceRules.orderedStream().forEach(rule -> rule.configure(rules));
				rules.anyRequest().authenticated();
			})
			.oauth2ResourceServer(resourceServer -> resourceServer
				.jwt(jwt -> jwt.decoder(jwtDecoder).jwtAuthenticationConverter(converter))
				.authenticationEntryPoint(handlers.authenticationEntryPoint())
				.accessDeniedHandler(handlers.accessDeniedHandler()))
			.exceptionHandling(exceptions -> exceptions
				.authenticationEntryPoint(handlers.authenticationEntryPoint())
				.accessDeniedHandler(handlers.accessDeniedHandler()));
		return http.build();
	}

	// By name: Spring MVC's HandlerMappingIntrospector is also a CorsConfigurationSource.
	@Bean(CORS_SOURCE)
	@ConditionalOnMissingBean(name = CORS_SOURCE)
	CorsConfigurationSource corsConfigurationSource(AlgoTradeSecurityProperties properties) {
		UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
		List<String> origins = properties.getCors().getAllowedOrigins().stream().map(String::trim)
				.filter(origin -> !origin.isEmpty()).toList();
		if (origins.isEmpty()) {
			return source; // no cross-origin access
		}
		CorsConfiguration cors = new CorsConfiguration();
		cors.setAllowedOrigins(origins);
		cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
		cors.setAllowedHeaders(List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE, RequestIdFilter.HEADER));
		cors.setExposedHeaders(List.of(RequestIdFilter.HEADER, HttpHeaders.RETRY_AFTER, HttpHeaders.WWW_AUTHENTICATE));
		cors.setAllowCredentials(true); // auth-service's refresh-token cookie
		cors.setMaxAge(3600L);
		source.registerCorsConfiguration("/**", cors);
		return source;
	}

	/** First filter of all, so the id is set before security runs and is in every log line. */
	@Bean
	FilterRegistrationBean<RequestIdFilter> requestIdFilter() {
		FilterRegistrationBean<RequestIdFilter> registration = new FilterRegistrationBean<>(new RequestIdFilter());
		registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
		return registration;
	}

	@Bean
	@ConditionalOnMissingBean
	CommonExceptionHandler commonExceptionHandler() {
		return new CommonExceptionHandler();
	}

	/** For services with a database or Redis. */
	@Configuration(proxyBeanMethods = false)
	@ConditionalOnClass(name = { "org.springframework.transaction.CannotCreateTransactionException",
			"org.springframework.dao.DataAccessResourceFailureException" })
	static class Outages {

		@Bean
		@ConditionalOnMissingBean
		OutageExceptionHandler outageExceptionHandler() {
			return new OutageExceptionHandler();
		}
	}
}
