package dev.guillen.ledger.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;

class SchedulingConfigTest {

  /** One thread per job: a job added without a thread would queue behind the others. */
  @Test
  void theSchedulerHasAThreadForEveryJob() throws Exception {
    long jobs =
        new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("dev.guillen.ledger")
                .stream()
                .flatMap(type -> type.getMethods().stream())
                .filter(method -> method.isAnnotatedWith(Scheduled.class))
                .count();
    Value threads =
        SchedulingConfig.class
            .getDeclaredMethod("taskScheduler", int.class)
            .getParameters()[0]
            .getAnnotation(Value.class);
    int defaultThreads = Integer.parseInt(threads.value().replaceAll(".*:(\\d+)\\}$", "$1"));

    assertThat(jobs).isPositive();
    assertThat(defaultThreads).isGreaterThanOrEqualTo((int) jobs);
  }
}
