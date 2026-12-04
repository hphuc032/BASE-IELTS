package com.baseielts.platform.config;

import jakarta.servlet.DispatcherType;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "base.gateway.enabled", havingValue = "true")
class StagingGatewayConfiguration {
    @Bean
    FilterRegistrationBean<StagingGatewayFilter> stagingGatewayRegistration(Environment environment) {
        var profiles = Set.copyOf(List.of(environment.getActiveProfiles()));
        boolean localDemo = profiles.equals(Set.of("demo")) && environment.getProperty("base.gateway.local-demo", Boolean.class, false);
        if (!localDemo && !profiles.equals(Set.of("staging")) && !profiles.equals(Set.of("staging", "demo"))) {
            throw new IllegalStateException("The fixture gateway requires the explicit demo or staging profile");
        }

        var verifier = new StagingGatewayFilter(
            environment.getProperty("BASE_GATEWAY_AUDIENCE"),
            environment.getProperty("BASE_GATEWAY_KEY_ID"),
            environment.getProperty("BASE_GATEWAY_KEY_HEX"),
            environment.getProperty("BASE_GATEWAY_PREVIOUS_KEY_ID"),
            environment.getProperty("BASE_GATEWAY_PREVIOUS_KEY_HEX"),
            environment.getProperty("BASE_GATEWAY_PREVIOUS_VALID_UNTIL"),
            Clock.systemUTC()
        );
        var registration = new FilterRegistrationBean<>(verifier);
        registration.setName("stagingGateway");
        registration.addUrlPatterns("/*");
        registration.setDispatcherTypes(DispatcherType.REQUEST);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        return registration;
    }
}
