package com.tomato.dtos;

import java.math.BigDecimal;
import java.time.Instant;

public final class OpsDtos {

    private OpsDtos() {
    }

    public record SurgeSnapshotResponse(
            String cell_key,
            double lat,
            double lng,
            long ready_demand,
            long available_riders,
            double demand_supply_ratio,
            BigDecimal surge_multiplier,
            Instant computed_at
    ) {
    }
}
