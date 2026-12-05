package com.vidya.tenant.datasource;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EnvironmentCredentialResolverTest {

    // A key that is never set as a real environment variable on a build machine.
    private static final String KEY = "VIDYA_TEST_ONLY_TENANT_DB_USER_7f3a";

    @Test
    void fallsBackToNamespacedDevConfigWhenEnvVarIsMissing() {
        MockEnvironment env = new MockEnvironment()
                .withProperty(EnvironmentCredentialResolver.CONFIG_FALLBACK_PREFIX + KEY, "dev_user");

        assertThat(new EnvironmentCredentialResolver(env).resolve(KEY)).isEqualTo("dev_user");
    }

    @Test
    void doesNotResolveUnprefixedProperties() {
        // A reference key must never reach arbitrary configuration (e.g. another secret).
        MockEnvironment env = new MockEnvironment().withProperty(KEY, "leaked");

        assertThatThrownBy(() -> new EnvironmentCredentialResolver(env).resolve(KEY))
                .isInstanceOf(CredentialResolutionException.class);
    }

    @Test
    void missingEverywhereFails() {
        assertThatThrownBy(() -> new EnvironmentCredentialResolver(new MockEnvironment()).resolve(KEY))
                .isInstanceOf(CredentialResolutionException.class);
    }

    @Test
    void blankKeyFails() {
        assertThatThrownBy(() -> new EnvironmentCredentialResolver(new MockEnvironment()).resolve(" "))
                .isInstanceOf(CredentialResolutionException.class);
    }
}
