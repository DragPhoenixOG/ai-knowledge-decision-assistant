package com.assistant.config;

import com.assistant.auth.OrgJwtAuthenticationConverter;
import jakarta.servlet.DispatcherType;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Route protection.
 *
 * <ul>
 *   <li>Public: {@code /api/auth/**} (register, login), {@code /api/ask} and
 *       {@code /api/public/**} (visitor-facing, identified by assistant token, not JWT),
 *       {@code GET /widget.js} (the embeddable widget) and the health check.</li>
 *   <li>{@code /api/dashboard/**}: requires a valid organization JWT. The organization id
 *       used by every dashboard query comes only from that token's subject, exposed to
 *       controllers as {@link com.assistant.auth.OrgPrincipal}; never from the request
 *       body, path or query string.</li>
 *   <li>Anything else is denied.</li>
 * </ul>
 */
@Configuration
public class SecurityConfig {

    private static final String DASHBOARD = "/api/dashboard/**";

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, JsonSecurityErrorHandlers errors) throws Exception {
        http
            .csrf(AbstractHttpConfigurer::disable)   // stateless bearer-token API, no cookies
            .httpBasic(AbstractHttpConfigurer::disable)
            .formLogin(AbstractHttpConfigurer::disable)
            .logout(AbstractHttpConfigurer::disable)
            .cors(Customizer.withDefaults())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                .requestMatchers("/api/auth/**", "/api/ask", "/api/ask/stream", "/api/public/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/widget.js").permitAll()
                .requestMatchers(DASHBOARD).authenticated()
                .anyRequest().denyAll())
            .oauth2ResourceServer(rs -> rs
                .bearerTokenResolver(dashboardOnlyBearerTokenResolver())
                .jwt(jwt -> jwt.jwtAuthenticationConverter(new OrgJwtAuthenticationConverter()))
                .authenticationEntryPoint(errors.authenticationEntryPoint())
                .accessDeniedHandler(errors.accessDeniedHandler()))
            .exceptionHandling(e -> e
                .authenticationEntryPoint(errors.authenticationEntryPoint())
                .accessDeniedHandler(errors.accessDeniedHandler()));
        return http.build();
    }

    /**
     * Bearer tokens are only read on dashboard routes. Public routes ignore any
     * Authorization header, so a stray or bogus header can't break the visitor widget.
     */
    private static BearerTokenResolver dashboardOnlyBearerTokenResolver() {
        DefaultBearerTokenResolver delegate = new DefaultBearerTokenResolver();
        RequestMatcher dashboard = PathPatternRequestMatcher.withDefaults().matcher(DASHBOARD);
        return request -> dashboard.matches(request) ? delegate.resolve(request) : null;
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /**
     * CORS. The visitor endpoints are called by the embed widget from any customer
     * website, so they accept every origin (no cookies are used, so this exposes nothing).
     * Everything else under /api is only callable from the dashboard frontend's origin.
     */
    @Bean
    CorsConfigurationSource corsConfigurationSource(AppProperties props) {
        CorsConfiguration publicApi = new CorsConfiguration();
        publicApi.setAllowedOriginPatterns(List.of("*"));
        publicApi.setAllowedMethods(List.of("GET", "POST", "OPTIONS"));
        publicApi.setAllowedHeaders(List.of(HttpHeaders.CONTENT_TYPE));
        publicApi.setMaxAge(3600L);

        CorsConfiguration dashboardApi = new CorsConfiguration();
        dashboardApi.setAllowedOrigins(List.of(props.normalizedBaseUrl()));
        dashboardApi.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        dashboardApi.setAllowedHeaders(List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE));
        dashboardApi.setMaxAge(3600L);

        // First matching pattern wins, so the public routes are registered first.
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/ask", publicApi);
        source.registerCorsConfiguration("/api/ask/stream", publicApi);
        source.registerCorsConfiguration("/api/public/**", publicApi);
        source.registerCorsConfiguration("/api/**", dashboardApi);
        return source;
    }
}
