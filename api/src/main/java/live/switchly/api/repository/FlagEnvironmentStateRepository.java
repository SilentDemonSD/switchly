package live.switchly.api.repository;

import live.switchly.api.model.FlagEnvironmentState;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FlagEnvironmentStateRepository extends JpaRepository<FlagEnvironmentState, UUID> {

    List<FlagEnvironmentState> findByFlagId(UUID flagId);

    Optional<FlagEnvironmentState> findByFlagIdAndEnvironmentId(UUID flagId, UUID environmentId);
}