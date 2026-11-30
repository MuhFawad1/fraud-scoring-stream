package io.github.muhfawad1.fraud;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class FraudModelTest {

  @Test
  void carriesItsVersionAndThresholds() throws Exception {
    try (FraudModel model = FraudModel.fromClasspath("/model/fraud-v1.onnx")) {
      assertThat(model.version()).isEqualTo("fraud-v1");
      assertThat(model.reviewThreshold())
          .isGreaterThan(0f)
          .isLessThanOrEqualTo(model.declineThreshold());
      assertThat(model.decide(model.declineThreshold())).isEqualTo(Decision.DECLINE);
      assertThat(model.decide(model.reviewThreshold())).isEqualTo(Decision.REVIEW);
      assertThat(model.decide(model.reviewThreshold() / 2)).isEqualTo(Decision.APPROVE);
    }
  }

  @Test
  void refusesAModelTrainedOnOtherFeatures() {
    assertThatThrownBy(() -> FraudModel.fromClasspath("/model-wrong-features.onnx"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("this build computes");
  }

  @Test
  void transactionValidation() {
    assertThatThrownBy(() -> Transaction.fromJson(Json.parse("{\"card_id\": \"c\"}")))
        .hasMessageContaining("transaction_id is required");
    assertThatThrownBy(() ->
            Transaction.fromJson(
                Json.parse(
                    "{\"transaction_id\":\"t\",\"card_id\":\"c\",\"timestamp\":1,\"amount\":-5,"
                        + "\"merchant_category\":\"grocery\",\"country\":\"US\",\"card_country\":\"US\"}")))
        .hasMessageContaining("amount must be a positive number");
  }
}
