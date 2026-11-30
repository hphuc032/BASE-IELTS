package com.baseielts.platform.content.exercise;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "base.exercise.enabled", havingValue = "true")
class ExerciseStaffSecurity {
    @Bean
    @Order(12)
    SecurityFilterChain exerciseTransport(HttpSecurity http, ExerciseStaffApi api) throws Exception {
        var path = PathPatternRequestMatcher.withDefaults();
        var routes = new OrRequestMatcher(
                path.matcher(HttpMethod.GET, ExerciseStaffApi.ROOT),
                path.matcher(HttpMethod.POST, ExerciseStaffApi.ROOT),
                path.matcher(HttpMethod.POST, ExerciseStaffApi.ROOT + ExerciseStaffApi.CLONES),
                path.matcher(HttpMethod.GET, ExerciseStaffApi.ROOT + ExerciseStaffApi.DRAFT),
                path.matcher(HttpMethod.PUT, ExerciseStaffApi.ROOT + ExerciseStaffApi.DRAFT),
                path.matcher(HttpMethod.GET, ExerciseStaffApi.ROOT + ExerciseStaffApi.PREVIEW));
        // Each matched operation invokes StaffAuthentication, including its AUTH-scoped CSRF check for writes.
        return http.securityMatcher(routes)
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }
}
