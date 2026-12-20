package co.ptm.embabeldemo.companynamer;

import com.embabel.agent.api.invocation.AgentInvocation;
import com.embabel.agent.core.AgentPlatform;
import com.embabel.agent.domain.io.UserInput;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/company-namer")
public class CompanyNamerController {

  private final AgentPlatform agentPlatform;

  public CompanyNamerController(AgentPlatform agentPlatform) {
    this.agentPlatform = agentPlatform;
  }

  @PostMapping
  public CompanyNamingReport nameCompany(@RequestBody CompanyNamerRequest request) {
    if (request == null || request.brief() == null || request.brief().isBlank()) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "brief must not be blank");
    }

    return AgentInvocation.create(agentPlatform, CompanyNamingReport.class)
        .invoke(new UserInput(request.brief()));
  }

  public record CompanyNamerRequest(String brief) {}
}
