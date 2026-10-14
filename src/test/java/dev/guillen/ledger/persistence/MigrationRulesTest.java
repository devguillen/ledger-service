package dev.guillen.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Rules every migration after the first release follows, so that it can run while replicas serve
 * traffic (see "Releases with migrations" in the runbook). V1 and V2 created the tables and are
 * exempt.
 */
class MigrationRulesTest {

  private static final Path MIGRATIONS = Path.of("src", "main", "resources", "db", "migration");
  private static final Pattern VERSION = Pattern.compile("V(\\d+)__.*\\.sql");
  private static final String LOCK_TIMEOUT = "SET LOCAL lock_timeout = '${ddlLockTimeout}'";

  private static final Pattern ALTER_TABLE =
      Pattern.compile("ALTER\\s+TABLE\\s+(\\S+)\\s+([^;]*);", Pattern.CASE_INSENSITIVE);
  private static final Pattern TRIGGER_DDL =
      Pattern.compile(
          "(CREATE|DROP)\\s+TRIGGER\\s+\\S+.*?\\sON\\s+(\\S+)", Pattern.CASE_INSENSITIVE);
  private static final Pattern DML =
      Pattern.compile(
          "\\bUPDATE\\s+\\S+(\\s+\\w+)?\\s+SET\\b|\\bINSERT\\s+INTO\\b|\\bDELETE\\s+FROM\\b",
          Pattern.CASE_INSENSITIVE);
  private static final Pattern INDEX_WITHOUT_CONCURRENTLY =
      Pattern.compile(
          "(CREATE|DROP)\\s+(UNIQUE\\s+)?INDEX\\s+(?!CONCURRENTLY)", Pattern.CASE_INSENSITIVE);
  private static final Pattern NEW_CONSTRAINT =
      Pattern.compile(
          "ADD\\s+CONSTRAINT\\s+\\S+\\s+(CHECK|FOREIGN\\s+KEY)[^;]*;", Pattern.CASE_INSENSITIVE);

  static Stream<Path> migrationsAfterTheFirstRelease() throws IOException {
    try (Stream<Path> files = Files.list(MIGRATIONS)) {
      List<Path> found =
          files
              .filter(file -> version(file) >= 3)
              .sorted((a, b) -> Integer.compare(version(a), version(b)))
              .toList();
      assertThat(found).as("migrations after V2").isNotEmpty();
      return found.stream();
    }
  }

  /**
   * A statement that needs a lock which blocks traffic must not wait for it behind a long
   * transaction: every request would queue behind the waiting lock request.
   */
  @ParameterizedTest
  @MethodSource("migrationsAfterTheFirstRelease")
  void ddlThatBlocksTrafficGivesUpAfterTheLockTimeout(Path file) throws IOException {
    String sql = sqlOf(file);
    if (takesALockThatBlocksTraffic(sql)) {
      assertThat(firstStatement(sql)).as(file.getFileName().toString()).isEqualTo(LOCK_TIMEOUT);
    }
  }

  /**
   * While a migration waits for a lock on one table it must not already hold a lock on another:
   * everything that touches the first table would wait too.
   */
  @ParameterizedTest
  @MethodSource("migrationsAfterTheFirstRelease")
  void blockingDdlTouchesOneTableAtMost(Path file) throws IOException {
    assertThat(tablesLockedAgainstTraffic(sqlOf(file)))
        .as(file.getFileName().toString())
        .hasSizeLessThanOrEqualTo(1);
  }

  /** Rewriting rows under a lock that blocks traffic blocks it for as long as the rewrite takes. */
  @ParameterizedTest
  @MethodSource("migrationsAfterTheFirstRelease")
  void blockingDdlChangesNoRows(Path file) throws IOException {
    String sql = sqlOf(file);
    if (takesALockThatBlocksTraffic(sql)) {
      assertThat(DML.matcher(sql).find()).as(file.getFileName() + " changes rows").isFalse();
    }
  }

  /** Index builds block no one while they wait, so they may wait as long as they need. */
  @ParameterizedTest
  @MethodSource("migrationsAfterTheFirstRelease")
  void indexesAreBuiltConcurrentlyAndWithoutALockTimeout(Path file) throws IOException {
    String sql = sqlOf(file);
    assertThat(INDEX_WITHOUT_CONCURRENTLY.matcher(sql).find())
        .as(file.getFileName() + " builds or drops an index without CONCURRENTLY")
        .isFalse();
    if (sql.toUpperCase().contains("CONCURRENTLY")) {
      assertThat(sql).as(file.getFileName().toString()).doesNotContainIgnoringCase("lock_timeout");
    }
  }

  /** Checking existing rows takes a long lock unless it is split into NOT VALID and VALIDATE. */
  @ParameterizedTest
  @MethodSource("migrationsAfterTheFirstRelease")
  void newConstraintsSkipExistingRowsAndAreValidatedLater(Path file) throws IOException {
    Matcher constraint = NEW_CONSTRAINT.matcher(sqlOf(file));
    while (constraint.find()) {
      assertThat(constraint.group())
          .as(file.getFileName().toString())
          .containsIgnoringCase("NOT VALID");
    }
  }

  private static boolean takesALockThatBlocksTraffic(String sql) {
    return !tablesLockedAgainstTraffic(sql).isEmpty();
  }

  private static Set<String> tablesLockedAgainstTraffic(String sql) {
    Set<String> tables = new TreeSet<>();
    Matcher trigger = TRIGGER_DDL.matcher(sql);
    while (trigger.find()) {
      tables.add(trigger.group(2).toLowerCase());
    }
    Matcher alter = ALTER_TABLE.matcher(sql);
    while (alter.find()) {
      // VALIDATE CONSTRAINT takes SHARE UPDATE EXCLUSIVE, which lets reads and writes through.
      if (!alter.group(2).trim().toUpperCase().startsWith("VALIDATE CONSTRAINT")) {
        tables.add(alter.group(1).toLowerCase());
      }
    }
    return tables;
  }

  private static String firstStatement(String sql) {
    return sql.substring(0, sql.indexOf(';')).trim();
  }

  /** The file without comments, with runs of whitespace collapsed. */
  private static String sqlOf(Path file) throws IOException {
    String text = Files.readString(file, StandardCharsets.UTF_8);
    return text.replaceAll("--[^\\n]*", " ").replaceAll("\\s+", " ").trim();
  }

  private static int version(Path file) {
    Matcher matcher = VERSION.matcher(file.getFileName().toString());
    return matcher.matches() ? Integer.parseInt(matcher.group(1)) : -1;
  }
}
