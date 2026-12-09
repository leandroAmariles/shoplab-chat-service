package com.shoplab.chat.infrastructure.out.intent;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.domain.model.enums.ModelIntentClass;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * What the chat depends on in the {@code ml-service} contract (specs/LAB-121, research R6). The contract is the pinned
 * copy of {@code openapi/ml/v1/ml-api.yaml}: the published {@code shoplab-contracts} package does not ship it yet. If
 * the service renames a route, a field or a class, this test fails before the adapter breaks in production.
 */
class MlServiceContractTests {

    private static Map<String, Object> contract;

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void load() throws IOException {
        try (InputStream stream = MlServiceContractTests.class.getResourceAsStream("/contracts/ml/ml-api.yaml")) {
            assertThat(stream).as("the pinned ml-api.yaml").isNotNull();
            contract = new Yaml().load(stream);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object parent, String... path) {
        Object current = parent;
        for (String key : path) {
            current = ((Map<String, Object>) current).get(key);
            assertThat(current).as("the contract has '%s'", String.join(".", path)).isNotNull();
        }
        return (Map<String, Object>) current;
    }

    private static Map<String, Object> schema(String name) {
        return map(contract, "components", "schemas", name);
    }

    @Test
    void classifiesOverPostV1Intent() {
        Map<String, Object> operation = map(contract, "paths", "/v1/intent", "post");

        assertThat(operation).containsEntry("operationId", "classifyIntent");
    }

    @Test
    void theErrorStatusesTheAdapterHandlesAreDeclared() {
        Map<String, Object> responses = map(contract, "paths", "/v1/intent", "post", "responses");

        assertThat(responses.keySet()).contains("200", "413", "422", "500", "503");
    }

    @Test
    void theRequestIsAListOfMessagesWithText() {
        assertThat(map(schema("IntentRequest"), "properties")).containsKey("messages");
        assertThat(map(schema("IntentMessage"), "properties")).containsKey("text");
        // The chat sends no language: it has to stay optional.
        assertThat(schema("IntentMessage").get("required")).isEqualTo(List.of("text"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theResponseCarriesTheModelVersionAndOneResultPerMessage() {
        Map<String, Object> properties = map(schema("IntentResponse"), "properties");

        assertThat(properties).containsKeys("modelVersion", "results");
        Map<String, Object> result = schema("IntentResult");
        assertThat((List<String>) result.get("required")).contains("intent", "probabilities");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theClassesAndTheProbabilitiesAreExactlyTheFiveOfTheModel() {
        List<String> expected = Arrays.stream(ModelIntentClass.values()).map(ModelIntentClass::externalValue).toList();
        Map<String, Object> result = schema("IntentResult");

        assertThat((List<String>) map(result, "properties", "intent").get("enum"))
                .containsExactlyInAnyOrderElementsOf(expected);
        Map<String, Object> probabilities = schema("IntentProbabilities");
        assertThat(map(probabilities, "properties").keySet()).containsExactlyInAnyOrderElementsOf(expected);
        assertThat((List<String>) probabilities.get("required")).containsExactlyInAnyOrderElementsOf(expected);
    }
}
