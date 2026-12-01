package live.switchly.api.service;

import live.switchly.api.exception.NotFoundException;
import live.switchly.api.model.Environment;
import live.switchly.api.model.Organization;
import live.switchly.api.model.Project;
import live.switchly.api.repository.EnvironmentRepository;
import live.switchly.api.repository.ProjectRepository;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

@Service
public class ProjectService {

    private static final List<String> DEFAULT_ENVIRONMENTS = List.of("dev", "staging", "prod");

    private final OrganizationService organizationService;
    private final ProjectRepository projectRepository;
    private final EnvironmentRepository environmentRepository;

    public ProjectService(OrganizationService organizationService,
                          ProjectRepository projectRepository,
                          EnvironmentRepository environmentRepository) {
        this.organizationService = organizationService;
        this.projectRepository = projectRepository;
        this.environmentRepository = environmentRepository;
    }

    public Project create(UUID organizationId, String name) {
        Organization organization = organizationService.findById(organizationId);  // 404 if it doesn't exist
        Project project = projectRepository.save(new Project(UUID.randomUUID(), organization.getId(), name));

        for (String key : DEFAULT_ENVIRONMENTS) {
            environmentRepository.save(new Environment(UUID.randomUUID(), project.getOrganizationId(), project.getId(), key));
        }
        return project;
    }

    public Project getById(UUID id) {
        return projectRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("Project " + id + " not found"));
    }

    public List<Project> getAllForOrganization(UUID organizationId) {
        organizationService.findById(organizationId);  // 404 if it doesn't exist
        return projectRepository.findByOrganizationId(organizationId);
    }

    public List<Environment> getEnvironments(UUID projectId) {
        getById(projectId);  // 404 if it doesn't exist
        return environmentRepository.findByProjectId(projectId).stream()
                .sorted(Comparator.comparing(environment -> DEFAULT_ENVIRONMENTS.indexOf(environment.getKey())))
                .toList();
    }
}