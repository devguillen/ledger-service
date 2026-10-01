package dev.guillen.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.application.hold.HoldService;
import dev.guillen.ledger.support.Api;
import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.MutableClock;
import dev.guillen.ledger.support.TestJwts;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Every money movement and hold transition records who did it: in the table, the event, the API.
 */
class AuditTrailApiIT extends IntegrationTest {

  @Autowired JdbcClient jdbc;
  @Autowired HoldService holdService;
  @Autowired MutableClock clock;

  private final String customerSub = "customer-" + UUID.randomUUID();
  private final String customer = TestJwts.token(customerSub, TestJwts.WALLET);
  private final String operatorSub = "operator-" + UUID.randomUUID();
  private final String operator = TestJwts.token(operatorSub, TestJwts.OPERATOR);

  @Test
  void aDepositRecordsTheOperatorWhoMadeIt() {
    UUID account = api().openAccount(customer, "BRL").id();

    UUID deposit = depositAs(operator, account, 1_000).id();

    assertThat(initiatedBy(deposit)).isEqualTo(operatorSub);
    assertThat(eventField(deposit, "initiatedBy")).isEqualTo(operatorSub);
    assertThat(api().get("/v1/transactions/" + deposit, TestJwts.operator()).text("initiatedBy"))
        .isEqualTo(operatorSub);
  }

  @Test
  void customersDoNotSeeWhichOperatorActedOnTheirAccount() {
    UUID account = api().openAccount(customer, "BRL").id();
    UUID deposit = depositAs(operator, account, 1_000).id();

    Api.Response asCustomer = api().get("/v1/transactions/" + deposit, customer);

    assertThat(asCustomer.status()).isEqualTo(200);
    assertThat(asCustomer.body().has("initiatedBy")).isFalse();
  }

  @Test
  void aTransferRecordsTheCustomerWhoSentIt() {
    UUID from = api().openAccount(customer, "BRL").id();
    depositAs(operator, from, 1_000);
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();

    UUID transfer = api().transfer(customer, from, to, 100, "BRL").id();

    assertThat(initiatedBy(transfer)).isEqualTo(customerSub);
    assertThat(eventField(transfer, "initiatedBy")).isEqualTo(customerSub);
  }

  @Test
  void aReversalRecordsTheOperatorWhoReversed() {
    UUID account = api().openAccount(customer, "BRL").id();
    UUID deposit = depositAs(TestJwts.operator(), account, 1_000).id();

    UUID reversal =
        api()
            .post("/v1/transactions/" + deposit + "/reversal", operator, Map.of("reason", "dup"))
            .id();

    assertThat(initiatedBy(reversal)).isEqualTo(operatorSub);
  }

  @Test
  void aHoldRecordsWhoAuthorizedItAndWhoCapturedIt() {
    UUID from = api().openAccount(customer, "BRL").id();
    depositAs(operator, from, 5_000);
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();
    String capturerSub = "capturer-" + UUID.randomUUID();
    UUID hold = authorizeAs(operator, from, to, 60).id();

    Api.Response captured =
        api()
            .post(
                "/v1/holds/" + hold + "/capture",
                TestJwts.token(capturerSub, TestJwts.OPERATOR),
                Map.of("amount", 1_000));

    assertThat(captured.text("authorizedBy")).isEqualTo(operatorSub);
    assertThat(captured.text("closedBy")).isEqualTo(capturerSub);
    assertThat(initiatedBy(UUID.fromString(captured.text("captureTransactionId"))))
        .isEqualTo(capturerSub);
    assertThat(eventField(hold, "authorizedBy", "HoldAuthorized")).isEqualTo(operatorSub);
    assertThat(eventField(hold, "capturedBy", "HoldCaptured")).isEqualTo(capturerSub);
  }

  @Test
  void aVoidRecordsWhoVoidedAndAnExpiryRecordsTheSystem() {
    UUID from = api().openAccount(customer, "BRL").id();
    depositAs(operator, from, 5_000);
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();
    UUID voided = authorizeAs(TestJwts.operator(), from, to, 3_600).id();
    UUID expiring = authorizeAs(TestJwts.operator(), from, to, 60).id();

    Api.Response afterVoid = api().post("/v1/holds/" + voided + "/void", operator, null);
    clock.advance(Duration.ofSeconds(61));
    holdService.expireDue(1_000);

    assertThat(afterVoid.text("closedBy")).isEqualTo(operatorSub);
    assertThat(eventField(voided, "voidedBy", "HoldVoided")).isEqualTo(operatorSub);
    assertThat(api().get("/v1/holds/" + expiring, operator).text("closedBy")).isEqualTo("system");
    assertThat(api().get("/v1/holds/" + voided, operator).text("authorizedBy")).isNotBlank();
  }

  private Api.Response depositAs(String token, UUID account, long amount) {
    return api()
        .post(
            "/v1/deposits",
            token,
            Map.of("accountId", account, "amount", amount, "currency", "BRL"));
  }

  private Api.Response authorizeAs(String token, UUID from, UUID to, long ttlSeconds) {
    return api()
        .post(
            "/v1/holds",
            token,
            Map.of(
                "accountId", from,
                "destinationAccountId", to,
                "amount", 1_000,
                "currency", "BRL",
                "expiresInSeconds", ttlSeconds));
  }

  private String initiatedBy(UUID transaction) {
    return jdbc.sql("SELECT initiated_by FROM ledger_transactions WHERE id = ?")
        .param(transaction)
        .query(String.class)
        .single();
  }

  private String eventField(UUID aggregate, String field) {
    return eventField(aggregate, field, "TransactionPosted");
  }

  private String eventField(UUID aggregate, String field, String eventType) {
    return jdbc.sql(
            "SELECT payload->>? FROM outbox_events WHERE aggregate_id = ? AND event_type = ?")
        .params(field, aggregate, eventType)
        .query(String.class)
        .single();
  }
}
