package co.ptm.embabeldemo.shopping;

import com.embabel.agent.api.invocation.AgentInvocation;
import com.embabel.agent.core.AgentPlatform;
import com.embabel.agent.core.Budget;
import com.embabel.agent.core.ProcessOptions;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/shopping")
public class ShoppingController {

  private final AgentPlatform agentPlatform;

  public ShoppingController(AgentPlatform agentPlatform) {
    this.agentPlatform = agentPlatform;
  }

  @PostMapping("/recommend")
  public ItemFromVendor recommend(@RequestBody ShoppingRequest request) {
    if (request == null || request.name() == null || request.name().isBlank()) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "name must not be blank");
    }
    if (request.description() == null || request.description().isBlank()) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "description must not be blank");
    }
    if (request.city() == null || request.city().isBlank()) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "city must not be blank");
    }
    if (request.country() == null || request.country().isBlank()) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "country must not be blank");
    }

    var item = new Item(request.name().strip(), request.description().strip());
    var location = new ShoppingLocation(request.city().strip(), request.country().strip());
    var budget = Budget.DEFAULT.withTokens(2_000_000);
    var processOptions =
        ProcessOptions.DEFAULT
            .withBudget(budget)
            .withProcessControl(
                ProcessOptions.DEFAULT
                    .getProcessControl()
                    .withEarlyTerminationPolicy(budget.earlyTerminationPolicy()));
    var result =
        AgentInvocation.create(agentPlatform, ItemFromVendor.class)
            .withProcessOptions(processOptions)
            .invoke(new ShoppingContext(item, location));
    if (result == null) {
      throw new ResponseStatusException(
          HttpStatus.BAD_GATEWAY, "The shopping agent ended without producing a recommendation");
    }
    return result;
  }

  public record ShoppingRequest(String name, String description, String city, String country) {}
}
