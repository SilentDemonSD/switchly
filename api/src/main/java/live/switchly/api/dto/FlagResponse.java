package live.switchly.api.dto;

import java.util.List;
import java.util.UUID;

public record FlagResponse(
        UUID id,
        UUID projectId,
        String key,
        String name,
        List<EnvironmentState> environments
) {

    public record EnvironmentState(UUID environmentId, String environmentKey, boolean enabled) {}
}