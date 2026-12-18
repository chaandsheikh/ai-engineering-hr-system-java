package org.studyeasy.hrassistant.config;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Checks the settings before anything else starts, so a missing secret or database URL is reported
 * as one plain message and not as some later error about a data source.
 */
@Configuration
public class SettingsCheck {

    @Bean
    static BeanFactoryPostProcessor settingsCheckBeforeAnythingElse(Environment environment) {
        return beanFactory -> Binder.get(environment).bind("assistant", Bindable.of(AssistantProperties.class));
    }
}
