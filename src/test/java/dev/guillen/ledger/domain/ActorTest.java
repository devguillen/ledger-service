package dev.guillen.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import org.junit.jupiter.api.Test;

class ActorTest {

  @Test
  void anActorIsTheSubjectThatActed() {
    assertThat(new Actor("operator-7").subject()).isEqualTo("operator-7");
    assertThat(Actor.SYSTEM.subject()).isEqualTo("system");
  }

  @Test
  void theServicesOwnActorsAreReserved() {
    assertThat(Actor.isReserved("system")).isTrue();
    assertThat(Actor.isReserved("unknown")).isTrue();
    assertThat(Actor.isReserved("operator-7")).isFalse();
    assertThat(Actor.isReserved(null)).isFalse();
  }

  @Test
  void anActorNeedsAUsableSubject() {
    assertThatNullPointerException().isThrownBy(() -> new Actor(null));
    assertThatIllegalArgumentException().isThrownBy(() -> new Actor(" "));
    assertThatIllegalArgumentException().isThrownBy(() -> new Actor("x".repeat(256)));
  }

  @Test
  void aSubjectMayUseTheFullLength() {
    assertThat(new Actor("x".repeat(255)).subject()).hasSize(255);
  }

  @Test
  void anActorPrintsAsItsSubject() {
    assertThat(new Actor("operator-7")).hasToString("operator-7");
  }
}
