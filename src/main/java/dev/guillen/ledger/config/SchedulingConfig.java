package dev.guillen.ledger.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Background jobs are on by default; tests turn them off and drive jobs explicitly. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "ledger.jobs.enabled", havingValue = "true", matchIfMissing = true)
class SchedulingConfig {

  /**
   * One thread per job, so a relay stuck on an unreachable broker (or a long reconciliation) never
   * delays hold expiry. The default scheduler runs every fixed-delay job on a single thread.
   */
  @Bean
  ThreadPoolTaskScheduler taskScheduler(@Value("${ledger.jobs.scheduler-threads:6}") int threads) {
    var scheduler = new ThreadPoolTaskScheduler();
    scheduler.setPoolSize(threads);
    scheduler.setThreadNamePrefix("ledger-job-");
    return scheduler;
  }
}
