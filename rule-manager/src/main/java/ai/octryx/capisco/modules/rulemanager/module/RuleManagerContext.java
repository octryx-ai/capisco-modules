package ai.octryx.capisco.modules.rulemanager.module;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;

/** Spring child context for the Rule Management module. */
@Configuration(proxyBeanMethods = false)
@ComponentScan(
        basePackages = "ai.octryx.capisco.modules.rulemanager",
        excludeFilters = @ComponentScan.Filter(
                type = FilterType.ASSIGNABLE_TYPE,
                classes = RuleManagerModule.class))
public class RuleManagerContext {

    @Bean
    RuleManagerModule ruleManagerModule() {
        return new RuleManagerModule();
    }
}
