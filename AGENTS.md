# AGENTS.md

## Stack and layout

- Java 25 toolchain (Gradle wrapper `9.9.4`), Spring Boot `4.2.0`, Embabel Agent `1.5.5` (`embabel-agent-starter-deepseek`, tests use `embabel-agent-test`).
- Single Gradle module; main code under `src/main/java/co/ptm/embabeldemo/`. No CI, lint, formatter, or codegen config exists.
- `companynamer/` is a complete Embabel agent (`@Agent` + `@Action` methods, `@AchievesGoal` export) with a REST controller.
- `shopping/` is a parallel multi-vendor shopping agent that uses `CoreToolGroups.WEB` and virtual-thread fan-out over up to 3 vendors (prompt asks for 2-3 to keep each LLM call inside the tool-iteration and token budget).

## Commands

- Build: `./gradlew build`
- All tests: `./gradlew test`
- Single test class: `./gradlew test --tests 'co.ptm.embabeldemo.EmbabeldemoApplicationTests'`
- Run app: `./gradlew bootRun`

## Environment gotchas

- `src/test/java/.../EmbabeldemoApplicationTests` is a full `@SpringBootTest`; it fails without `DEEPSEEK_API_KEY` (or `embabel.agent.platform.models.deepseek.api-key`) because Embabel's DeepSeek config requires it at startup.
- `application.yaml` points the `parallel` MCP client at `https://mcp.parallel.ai` and enables the `web` tool group (`web_search`, `web_fetch`) via provider `Parallel`. The shopping agent and live web searches need network access and this MCP setup; `spring.ai.mcp.client.initialized: false` only defers MCP initialization.
- Default LLM is `deepseek-v4-flash` (Embabel 1.5.5's model name; DeepSeek routes it to V4.1-Flash). Virtual threads and ANSI output are enabled in `application.yaml`.

## Embabel conventions in this repo

- Agent input/output types are Java `record`s declared package-privately in the same file as the agent (e.g. `ShoppingContext`, `VendorOffers`, `CompanyNamingReport`). Keep them top-level in that file so Embabel can use them as blackboard/goal types.
- Controllers never call agents directly. They validate the request, then use `AgentInvocation.create(agentPlatform, ReturnType.class).invoke(input)` to invoke the `@Agent`.
- Exported goals use `@AchievesGoal(export = @Export(remote = true, name = "...", startingInputTypes = {...}))`.
- Shopping flow: `findVendors` -> `gatherOffers` (parallel per-vendor `getOffer` validation of price/URL/official host/ships-to-location) -> `recommendOffer` (LLM picks a zero-based index, validated against results).
- Company naming flow: `suggestNames` -> `checkDomains`, with quota-free DNS checks in `DomainAvailabilityService` cached by normalized domain. It uses a package-private `DnsResolver` constructor for testability.
- `DomainAvailabilityService` and `CompanyNamer` include Embabel's Apache 2.0 header; new files in `companynamer/` follow that style, while `shopping/` files do not.

## API endpoints

- `POST /api/company-namer` with `{"brief": "..."}` returns a `CompanyNamingReport`.
- `POST /api/shopping/recommend` with `{"name","description","city","country"}` returns an `ItemFromVendor`.
