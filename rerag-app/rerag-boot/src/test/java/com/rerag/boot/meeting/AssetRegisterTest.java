package com.rerag.boot.meeting;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class AssetRegisterTest {
    private final String original = "A01 维护单\n12 元";
    private AssetRegister.Asset item(Instant until) {
        return new AssetRegister.Asset("T-100", 2, "东区", "小厅", "A01", "A", original, until);
    }

    @Test void exactFieldsCannotBeReplacedByFuzzyOrPartialNumbers() {
        var asset = item(Instant.MAX);
        assertThat(AssetRegister.issue(asset, original)).isEmpty();
        assertThat(AssetRegister.issue(asset, original.replace("A01","AO1"))).isEqualTo("MODEL_MISMATCH");
        for (var text : new String[]{"A01 维护单\n1 2 元","A01 维护单\n12 美元",original+"\n新规作废"}) {
            assertThat(AssetRegister.issue(asset,text)).isEqualTo("FIELD_MISMATCH");
        }
        assertThat(AssetRegister.issue(item(Instant.EPOCH),original)).isEqualTo("EXPIRED");
    }
}
