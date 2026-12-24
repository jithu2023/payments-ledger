package dev.jithu.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import dev.jithu.ledger.domain.TransferCommand;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TransferCommandTest {

    private final UUID a = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private final UUID b = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    @Test
    void sameRequestHashesTheSame() {
        assertThat(new TransferCommand(a, b, 500, "INR").requestHash())
                .isEqualTo(new TransferCommand(a, b, 500, "INR").requestHash())
                .hasSize(64);
    }

    @Test
    void anyChangedFieldChangesTheHash() {
        String base = new TransferCommand(a, b, 500, "INR").requestHash();
        assertThat(new TransferCommand(b, a, 500, "INR").requestHash()).isNotEqualTo(base);
        assertThat(new TransferCommand(a, b, 501, "INR").requestHash()).isNotEqualTo(base);
        assertThat(new TransferCommand(a, b, 500, "USD").requestHash()).isNotEqualTo(base);
    }
}
