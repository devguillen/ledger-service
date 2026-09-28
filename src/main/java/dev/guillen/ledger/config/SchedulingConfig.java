package dev.guillen.ledger.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Background jobs are on by default; tests turn them off and drive jobs explicitly. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "ledger.jobs.enabled", havingValue = "true", matchIfMissing = true)
class SchedulingConfig {}
