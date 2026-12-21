package com.tomato.live;

import java.util.HashMap;
import java.util.Map;

/**
 * Enables atomic Redis rate limiting with a tight auth limit (3 req / 60s) to verify 429 behavior live.
 */
public class RateLimitTestProfile extends LiveIntegrationTestProfile {

    @Override
    public Map<String, String> getConfigOverrides() {
        Map<String, String> props = new HashMap<>(super.getConfigOverrides());
        props.put("tomato.rate-limit.enabled", "true");
        props.put("tomato.rate-limit.window-seconds", "60");
        props.put("tomato.rate-limit.auth-limit", "3");
        return props;
    }
}
