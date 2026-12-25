package com.eventsphere.config;

import com.eventsphere.security.GenericAuthenticationEntryPoint;
import com.eventsphere.security.SupabaseJwtAuthConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.CrossOriginResourcePolicyHeaderWriter.CrossOriginResourcePolicy;
import org.springframework.security.web.header.writers.DelegatingRequestMatcherHeaderWriter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

/**
 * OAuth2 Resource Server protecting API routes with Supabase-issued JWTs.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private final SupabaseJwtAuthConverter supabaseJwtAuthConverter;

    public SecurityConfig(SupabaseJwtAuthConverter supabaseJwtAuthConverter) {
        this.supabaseJwtAuthConverter = supabaseJwtAuthConverter;
    }


    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        GenericAuthenticationEntryPoint unauthorized = new GenericAuthenticationEntryPoint();
        http
                .cors(Customizer.withDefaults())
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // Policy 2.2 statement 7 / ZAP Z-05 (D-13): security headers on API responses.
                // Spring Security already sends nosniff, X-Frame-Options: DENY, HSTS (HTTPS) and no-cache.
                .headers(headers -> headers
                        .crossOriginResourcePolicy(corp -> corp.policy(CrossOriginResourcePolicy.SAME_ORIGIN))
                        .referrerPolicy(ref -> ref.policy(ReferrerPolicy.NO_REFERRER))
                        // JSON API responses never need to load content; Swagger UI pages are left untouched.
                        .addHeaderWriter(new DelegatingRequestMatcherHeaderWriter(
                                new AntPathRequestMatcher("/api/**"),
                                new StaticHeadersWriter("Content-Security-Policy",
                                        "default-src 'none'; frame-ancestors 'none'"))))
                // Policy 2.2 statement 7: generic 401 with no token details.
                .exceptionHandling(ex -> ex.authenticationEntryPoint(unauthorized))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers("/error").permitAll()
                        // Public Interface module — no Supabase JWT required
                        .requestMatchers("/api/public/**").permitAll()
                        // Policy 2.4 (RSK-04): Stripe sends no JWT; the controller verifies its signature
                        .requestMatchers(HttpMethod.POST, "/api/v1/stripe/webhook").permitAll()
                        // WebSocket handshake; the STOMP CONNECT frame is authenticated in WebSocketConfig
                        .requestMatchers("/ws/**").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        // Policy 2.1 statement 2: role zones
                        .requestMatchers("/api/v1/superadmin/**").hasRole("SUPER_ADMIN")
                        .requestMatchers("/api/v1/tenantadmin/**").hasRole("TENANT_ADMIN")
                        .requestMatchers("/api/v1/organizers/tickets/validate")
                                .hasAnyRole("ORGANIZER", "CO_ORGANIZER", "GATE_SCANNER")
                        .requestMatchers("/api/v1/organizers/**").hasAnyRole("ORGANIZER", "CO_ORGANIZER")
                        // Policy 2.3 statement 3 (RSK-03): legacy /api/v1/gate/** retired; falls through to denyAll().
                        .requestMatchers("/api/v1/attendee/**").hasRole("ATTENDEE")
                        .requestMatchers("/api/v1/payouts/**").hasAnyRole("TENANT_ADMIN", "SUPER_ADMIN")
                        // Any signed-in user; object checks happen in the services
                        .requestMatchers("/api/identity/**", "/api/v1/notifications/**",
                                "/api/v1/events/**", "/api/v1/public/**").authenticated()
                        // Policy 2.1 statement 1: deny by default
                        .anyRequest().denyAll())
                // The JwtDecoder bean in SupabaseJwtConfig enforces algorithm, issuer, audience and expiry.
                .oauth2ResourceServer(oauth2 -> oauth2
                        .authenticationEntryPoint(unauthorized)
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(supabaseJwtAuthConverter)));
        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(List.of("http://localhost:3000", "https://eventsphere-ashy.vercel.app", "http://localhost:5173"));
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        configuration.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}
