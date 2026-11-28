package live.switchly.api.service;

import live.switchly.api.exception.NotFoundException;
import live.switchly.api.model.Environment;
import live.switchly.api.model.Organization;
import live.switchly.api.model.Project;
import live.switchly.api.repository.EnvironmentRepository;
import live.switchly.api.repository.ProjectRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Service
public class ProjectService {

    private final OrganizationService organizationService;
    private final ProjectRepository projectRepository;
    private final EnvironmentRepository environmentRepository;

    private static final List<String> DEFAULT_ENVIRONMENTS = List.of("dev", "staging", "prod");

    public ProjectService(OrganizationService organizationService, ProjectRepository projectRepository, EnvironmentRepository environmentRepository) {
        this.organizationService = organizationService;
        this.projectRepository = projectRepository;
        this.environmentRepository = environmentRepository;

    }

    public Project create(UUID organizationId, String name) {
        Organization organization = organizationService.findById(organizationId);  // 404 if it doesn't exist
        Project project = new Project(UUID.randomUUID(), organization.getId(), name);
        projectRepository.save(project);

        for(String environment : DEFAULT_ENVIRONMENTS) {
            environmentRepository.save(new Environment(UUID.randomUUID(), organizationId, project.getId(), environment));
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
}