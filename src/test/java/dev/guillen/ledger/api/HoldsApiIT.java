package dev.guillen.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.application.hold.HoldService;
import dev.guillen.ledger.application.port.AccountRepository;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.support.Api;
import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.MutableClock;
import dev.guillen.ledger.support.TestJwts;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

class HoldsApiIT extends IntegrationTest {

  @Autowired HoldService holdService;
  @Autowired AccountRepository accounts;
  @Autowired MutableClock clock;
  @Autowired JdbcClient jdbc;
  @Autowired MeterRegistry meters;
  @Autowired TransactionTemplate transactions;

  private final String payer = TestJwts.wallet();
  private final String merchant = TestJwts.wallet();
  private final String operator = TestJwts.operator();

  @Test
  void authorizingReservesFundsWithoutMovingThem() {
    UUID from = api().fundedAccount(payer, "BRL", 10_000);
    UUID to = api().openAccount(merchant, "BRL").id();
    Instant before = clock.instant();

    Api.Response hold = authorize(from, to, 4_000, null);

    assertThat(hold.status()).isEqualTo(201);
    assertThat(hold.headers().getLocation()).hasPath("/v1/holds/" + hold.id());
    assertThat(hold.text("status")).isEqualTo("ACTIVE");
    assertThat(hold.number("amount")).isEqualTo(4_000);
    assertThat(hold.text("currency")).isEqualTo("BRL");
    assertThat(Instant.parse(hold.text("expiresAt")))
        .isBetween(before.plus(Duration.ofDays(7)), clock.instant().plus(Duration.ofDays(7)));
    Api.Response account = api().get("/v1/accounts/" + from, payer);
    assertThat(account.number("balance")).isEqualTo(10_000);
    assertThat(account.number("heldAmount")).isEqualTo(4_000);
    assertThat(account.number("availableBalance")).isEqualTo(6_000);
  }

  @Test
  void authorizingNeverWaitsForWritersOfTheMerchantAccount() throws Exception {
    UUID from = api().fundedAccount(payer, "BRL", 10_000);
    UUID to = api().openAccount(merchant, "BRL").id();
    var merchantBusy = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    // Another transaction is moving money on the merchant account. It locks the row the way every
    // writer does, through the repository, so this test fails if that lock ever becomes FOR UPDATE:
    // the hold's foreign key to the merchant would then have to wait for it. The writer runs on a
    // thread of its own, not on the common pool: the JDK HttpClient behind api() completes
    // responses on that pool, which has a single worker on a 2-CPU machine such as CI.
    CompletableFuture<Void> writer =
        CompletableFuture.runAsync(
            () ->
                transactions.executeWithoutResult(
                    status -> {
                      accounts.lockAll(List.of(new AccountId(to)));
                      merchantBusy.countDown();
                      awaitQuietly(release);
                    }),
            Thread.ofPlatform().name("merchant-writer")::start);
    assertThat(merchantBusy.await(10, TimeUnit.SECONDS)).isTrue();

    long started = System.nanoTime();
    Api.Response hold = authorize(from, to, 1_000, null);
    Duration took = Duration.ofNanos(System.nanoTime() - started);
    release.countDown();
    writer.get(10, TimeUnit.SECONDS);

    assertThat(hold.status()).isEqualTo(201);
    assertThat(took).isLessThan(Duration.ofSeconds(2));
  }

  @Test
  void cannotAuthorizeMoreThanIsAvailable() {
    UUID from = api().fundedAccount(payer, "BRL", 1_000);
    UUID to = api().openAccount(merchant, "BRL").id();

    Api.Response hold = authorize(from, to, 1_001, null);

    assertThat(hold.status()).isEqualTo(422);
    assertThat(hold.code()).isEqualTo("INSUFFICIENT_FUNDS");
  }

  @Test
  void partialCaptureMovesTheCapturedAmountAndReleasesTheRest() {
    UUID from = api().fundedAccount(payer, "BRL", 10_000);
    UUID to = api().openAccount(merchant, "BRL").id();
    UUID hold = authorize(from, to, 4_000, null).id();
    double capturesBefore = holdEvents("captured");

    Api.Response captured = capture(hold, 1_500);

    assertThat(captured.status()).isEqualTo(200);
    assertThat(captured.text("status")).isEqualTo("CAPTURED");
    assertThat(captured.number("capturedAmount")).isEqualTo(1_500);
    Api.Response source = api().get("/v1/accounts/" + from, payer);
    assertThat(source.number("balance")).isEqualTo(8_500);
    assertThat(source.number("availableBalance")).isEqualTo(8_500);
    assertThat(api().balance(merchant, to)).isEqualTo(1_500);
    Api.Response transaction =
        api().get("/v1/transactions/" + captured.text("captureTransactionId"), operator);
    assertThat(transaction.text("type")).isEqualTo("HOLD_CAPTURE");
    assertThat(holdEvents("captured") - capturesBefore).isEqualTo(1.0);
  }

  @Test
  void voidingReleasesTheFundsAndEndsTheHold() {
    UUID from = api().fundedAccount(payer, "BRL", 10_000);
    UUID to = api().openAccount(merchant, "BRL").id();
    UUID hold = authorize(from, to, 4_000, null).id();

    Api.Response voided = voidHold(hold);
    Api.Response captureAfterVoid = capture(hold, 100);

    assertThat(voided.status()).isEqualTo(200);
    assertThat(voided.text("status")).isEqualTo("VOIDED");
    assertThat(api().get("/v1/accounts/" + from, payer).number("availableBalance"))
        .isEqualTo(10_000);
    assertThat(captureAfterVoid.status()).isEqualTo(409);
    assertThat(captureAfterVoid.code()).isEqualTo("HOLD_NOT_ACTIVE");
  }

  @Test
  void anExpiredHoldCannotBeCapturedAndIsReleasedByTheSweeper() {
    UUID from = api().fundedAccount(payer, "BRL", 10_000);
    UUID to = api().openAccount(merchant, "BRL").id();
    UUID hold = authorize(from, to, 4_000, 60L).id();

    clock.advance(Duration.ofSeconds(61));
    Api.Response lateCapture = capture(hold, 4_000);
    int expired = holdService.expireDue(1_000);

    assertThat(lateCapture.status()).isEqualTo(409);
    assertThat(lateCapture.code()).isEqualTo("HOLD_EXPIRED");
    assertThat(expired).isPositive();
    assertThat(api().get("/v1/holds/" + hold, operator).text("status")).isEqualTo("EXPIRED");
    assertThat(api().get("/v1/accounts/" + from, payer).number("availableBalance"))
        .isEqualTo(10_000);
    assertThat(capture(hold, 4_000).code()).isEqualTo("HOLD_EXPIRED");
    assertThat(voidHold(hold).code()).isEqualTo("HOLD_EXPIRED");
  }

  @Test
  void cannotCaptureMoreThanWasAuthorized() {
    UUID from = api().fundedAccount(payer, "BRL", 10_000);
    UUID to = api().openAccount(merchant, "BRL").id();
    UUID hold = authorize(from, to, 4_000, null).id();

    Api.Response response = capture(hold, 4_001);

    assertThat(response.status()).isEqualTo(422);
    assertThat(response.code()).isEqualTo("CAPTURE_EXCEEDS_HOLD");
  }

  @Test
  void retryingACaptureDoesNotMoveMoneyTwice() {
    UUID from = api().fundedAccount(payer, "BRL", 10_000);
    UUID to = api().openAccount(merchant, "BRL").id();
    UUID hold = authorize(from, to, 4_000, null).id();
    String path = "/v1/holds/" + hold + "/capture";

    Api.Response first = api().post(path, operator, "capture-1", Map.of("amount", 1_000));
    Api.Response retry = api().post(path, operator, "capture-1", Map.of("amount", 1_000));

    assertThat(first.status()).isEqualTo(200);
    assertThat(retry.status()).isEqualTo(200);
    assertThat(retry.replayed()).isTrue();
    assertThat(retry.text("captureTransactionId")).isEqualTo(first.text("captureTransactionId"));
    assertThat(retry.body()).as("a replay returns the original response").isEqualTo(first.body());
    assertThat(api().balance(merchant, to)).isEqualTo(1_000);
  }

  @Test
  void unknownHoldIsNotFound() {
    Api.Response get = api().get("/v1/holds/" + UUID.randomUUID(), operator);
    Api.Response capture = capture(UUID.randomUUID(), 1);

    assertThat(get.status()).isEqualTo(404);
    assertThat(get.code()).isEqualTo("HOLD_NOT_FOUND");
    assertThat(capture.status()).isEqualTo(404);
    assertThat(capture.code()).isEqualTo("HOLD_NOT_FOUND");
  }

  @Test
  void holdsAreAnOperatorCapability() {
    UUID from = api().fundedAccount(payer, "BRL", 10_000);
    UUID to = api().openAccount(merchant, "BRL").id();

    Api.Response response =
        api()
            .post(
                "/v1/holds",
                payer,
                Map.of(
                    "accountId", from, "destinationAccountId", to, "amount", 1, "currency", "BRL"));

    assertThat(response.status()).isEqualTo(403);
  }

  @Test
  void timeToLiveBelowOneMinuteIsABadRequest() {
    UUID from = api().fundedAccount(payer, "BRL", 10_000);
    UUID to = api().openAccount(merchant, "BRL").id();

    Api.Response response = authorize(from, to, 100, 30L);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.code()).isEqualTo("VALIDATION_FAILED");
  }

  @Test
  void everyTransitionIsRecordedInTheOutbox() {
    UUID from = api().fundedAccount(payer, "BRL", 10_000);
    UUID to = api().openAccount(merchant, "BRL").id();
    UUID captured = authorize(from, to, 1_000, null).id();
    capture(captured, 1_000);
    UUID voided = authorize(from, to, 1_000, null).id();
    voidHold(voided);

    assertThat(eventsFor(captured)).containsExactly("HoldAuthorized", "HoldCaptured");
    assertThat(eventsFor(voided)).containsExactly("HoldAuthorized", "HoldVoided");
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await(30, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private List<String> eventsFor(UUID hold) {
    return jdbc.sql(
            "SELECT event_type FROM outbox_events WHERE aggregate_id = ? ORDER BY created_at, id")
        .param(hold)
        .query(String.class)
        .list();
  }

  private double holdEvents(String event) {
    var counter = meters.find("ledger.holds").tag("event", event).counter();
    return counter == null ? 0 : counter.count();
  }

  private Api.Response authorize(UUID from, UUID to, long amount, Long ttlSeconds) {
    var body = new HashMap<String, Object>();
    body.put("accountId", from);
    body.put("destinationAccountId", to);
    body.put("amount", amount);
    body.put("currency", "BRL");
    if (ttlSeconds != null) {
      body.put("expiresInSeconds", ttlSeconds);
    }
    return api().post("/v1/holds", operator, body);
  }

  private Api.Response capture(UUID hold, long amount) {
    return api().post("/v1/holds/" + hold + "/capture", operator, Map.of("amount", amount));
  }

  private Api.Response voidHold(UUID hold) {
    return api().post("/v1/holds/" + hold + "/void", operator, null);
  }
}
