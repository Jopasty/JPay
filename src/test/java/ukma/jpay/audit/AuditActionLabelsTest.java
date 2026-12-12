package ukma.jpay.audit;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import ukma.jpay.JPayApplication;

import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class AuditActionLabelsTest {

    @Test
    void knownActionsReadAsWhatSomeoneDid() {
        assertThat(AuditActionLabels.label("PAYMENT_REFUND")).isEqualTo("Refunded a payment");
        assertThat(AuditActionLabels.label("MERCHANT_API_KEY_ISSUE")).isEqualTo("Issued an API key");
        assertThat(AuditActionLabels.label("USER_SET_ENABLED")).isEqualTo("Enabled or disabled a user");
    }

    @Test
    void anUnknownActionKeepsItsCode() {
        assertThat(AuditActionLabels.label("SOMETHING_NEW")).isEqualTo("SOMETHING_NEW");
        assertThat(AuditActionLabels.label("PaymentServiceImpl.create")).isEqualTo("PaymentServiceImpl.create");
    }

    @Test
    void everyActionInTheCodeHasALabel() {
        Set<String> actions = new ClassFileImporter()
                .withImportOption(new ImportOption.DoNotIncludeTests())
                .importPackagesOf(JPayApplication.class).stream()
                .flatMap(type -> type.getMethods().stream())
                .filter(method -> method.isAnnotatedWith(AuditAction.class))
                .map(method -> method.getAnnotationOfType(AuditAction.class).value())
                .collect(Collectors.toSet());

        assertThat(actions).contains("PAYMENT_REFUND");
        assertThat(AuditActionLabels.all()).containsKeys(actions.toArray(String[]::new));
    }
}
