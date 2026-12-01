package com.velora.store;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
    
@Configuration
public class SecurityConfig {
    @Value("${velora.admin.token:}") private String adminToken;

    @Bean
    SecurityFilterChain storefrontSecurity(HttpSecurity http) throws Exception {
        http
            // The storefront has no login/session cookies. Checkout is JSON-only and the
            // Stripe webhook authenticates with Stripe's signed request header.
            .csrf(csrf -> csrf.disable())
            .cors(cors -> cors.disable())
            .formLogin(form -> form.disable())
            .httpBasic(basic -> basic.disable())
            .logout(logout -> logout.disable())
            .requestCache(cache -> cache.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/", "/index.html", "/styles.css", "/app.js", "/favicon.ico", "/admin.html", "/admin.css", "/admin.js", "/error", "/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/products").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/checkout", "/api/newsletter", "/api/stripe/webhook").permitAll()
                .requestMatchers("/api/admin/**").access((authentication, context) -> new AuthorizationDecision(adminAuthorized(context.getRequest())))
                .anyRequest().denyAll())
            .headers(headers -> headers
                .contentSecurityPolicy(csp -> csp.policyDirectives(
                    "default-src 'self'; script-src 'self' https://unpkg.com 'unsafe-eval'; " +
                    "style-src 'self' https://fonts.googleapis.com; font-src 'self' https://fonts.gstatic.com; " +
                    "img-src 'self' https://images.unsplash.com data:; connect-src 'self'; " +
                    "form-action 'self' https://checkout.stripe.com; frame-ancestors 'none'; " +
                    "base-uri 'self'; object-src 'none'"))
                .frameOptions(frame -> frame.deny())
                .contentTypeOptions(Customizer.withDefaults())
                .referrerPolicy(referrer -> referrer.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                .permissionsPolicyHeader(policy -> policy.policy("camera=(), microphone=(), geolocation=()"))
                .httpStrictTransportSecurity(hsts -> hsts.includeSubDomains(true).maxAgeInSeconds(31_536_000)));
        return http.build();
    }

    private boolean adminAuthorized(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        String supplied = header != null && header.startsWith("Bearer ") ? header.substring(7) : "";
        return adminToken != null && adminToken.length() >= 32 && supplied.length() <= 512 &&
            MessageDigest.isEqual(adminToken.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8));
    }
}
