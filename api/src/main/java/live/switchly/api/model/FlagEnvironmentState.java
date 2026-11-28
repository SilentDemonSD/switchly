package live.switchly.api.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "flag_environment_state")
public class FlagEnvironmentState {

    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "organization_id")
    private UUID organizationId;

    @Column(name = "flag_id")
    private UUID flagId;

    @Column(name = "environment_id")
    private UUID environmentId;

    @Column(name = "enabled")
    private boolean enabled;

    protected FlagEnvironmentState() {
        // for JPA
    }

    public FlagEnvironmentState(UUID id, UUID organizationId, UUID flagId, UUID environmentId, boolean enabled) {
        this.id = id;
        this.organizationId = organizationId;
        this.flagId = flagId;
        this.environmentId = environmentId;
        this.enabled = enabled;
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public UUID getFlagId() { return flagId; }
    public UUID getEnvironmentId() { return environmentId; }
    public boolean isEnabled() { return enabled; }

    public void setEnabled(boolean enabled) { this.enabled = enabled; }
}