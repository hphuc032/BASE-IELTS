package com.baseielts.platform.content.publication;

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

import static com.baseielts.platform.content.publication.PublicationStaffApi.*;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "base.publication.enabled", havingValue = "true")
class PublicationStaffSecurity {
    @Bean
    @Order(13)
    SecurityFilterChain publicationTransport(HttpSecurity security, PublicationStaffApi api) throws Exception {
        var path = PathPatternRequestMatcher.withDefaults();
        var routes = new OrRequestMatcher(
            path.matcher(HttpMethod.POST, ROOT + PUBLISH),
            path.matcher(HttpMethod.POST, ROOT + WITHDRAW),
            path.matcher(HttpMethod.POST, ROOT + ARCHIVE),
            path.matcher(HttpMethod.GET, ROOT + HISTORY));
        // The exact controllers perform M1 AUTH and scoped CSRF inside StaffAuthentication.
        return security.securityMatcher(routes)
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
