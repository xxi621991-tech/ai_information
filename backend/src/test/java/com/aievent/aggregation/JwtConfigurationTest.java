package com.aievent.aggregation;

import com.aievent.aggregation.config.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.assertThat;

class JwtConfigurationTest {
    @Test void missingSigningKeyPreventsAuthenticationServiceStartup() {
        new ApplicationContextRunner().withUserConfiguration(JwtService.class)
            .withPropertyValues("app.jwt.expiration-ms=3600000")
            .run(context -> assertThat(context).hasFailed());
    }
    @Test void shortSigningKeyIsRejected() {
        new ApplicationContextRunner().withUserConfiguration(JwtService.class)
            .withPropertyValues("app.jwt.secret=short", "app.jwt.expiration-ms=3600000")
            .run(context -> assertThat(context).hasFailed());
    }
    @Test void suppliedLongSigningKeyStartsAuthenticationService() {
        new ApplicationContextRunner().withUserConfiguration(JwtService.class)
            .withPropertyValues("app.jwt.secret=long-test-secret-at-least-32-characters", "app.jwt.expiration-ms=3600000")
            .run(context -> assertThat(context).hasNotFailed());
    }
}

