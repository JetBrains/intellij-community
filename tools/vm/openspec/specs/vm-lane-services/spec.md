---
name: vm-lane-services
description: Requirements for the lane services that a lane IDE talks to instead of production, and for the control route of each service.
style: openspec-1
targets:
  - community/tools/vm/crates/avl-guest/src/lane.rs
  - community/tools/vm/crates/avl-guest/src/lane/package.rs
  - community/tools/vm/crates/avl-guest/src/lane/services.rs
  - community/tools/vm/crates/avl-guest/src/lane/services/*.rs
  - community/tools/vm/crates/avl-guest/src/lane/services/cloud/*.rs
  - community/tools/vm/crates/avl-guest/src/lane/services/cloud/spawner/*.rs
  - community/tools/vm/crates/avl-guest/testdata/lane-services/*
  - plugins/air/tests/integration/bridge/resident/tests/AirLaneService*.kt
---

# vm-lane-services

Status: Draft
Date: 2026-12-29

## Purpose

A lane IDE must reach no production service. So the guest agent serves four lane services on the guest loopback. They
are the fake ACP registry, the JetBrains Cloud emulator, the feedback capture and the Codex mock model. Each service also
has a control route. An in-IDE scenario body uses that route to arm a fault or to read what the IDE sent.

[The UI-lane Controller](../vm-lane-suite-selection/spec.md) specifies the guest agent.
[Flow UI Scenarios](../../../../../../plugins/air/openspec/specs/air-testing-ui-suite-documents/spec.md) specifies the scenario programs.

## Goals

- A scenario body steers each service and reads its record through one protocol.

## Non-goals

- Choosing the ports and the token. The lane identity derives them.
- Starting and stopping the services. The lane daemon owns them.

## Concepts

The service names of the control route are `registry`, `cloud`, `feedback` and `codex`. The lane-service token is the
lane secret with the purpose `air-lane-services`, and the IDE reads it from `lane-services.json`.
The registry serves these paths to the IDE:
| path | answer |
| --- | --- |
| `/registry.json` | the agents of the lane, with the archive of the platform of the guest |
| `/packages/acp-fake-agent-<platform>.zip` | the archive of the platform of the guest |
| any other path | 404 with an empty body |
The platform of the guest is `darwin-aarch64`, `linux-aarch64` or `linux-x86_64`. The registry lists no other platform,
so an IDE of another platform finds no package, and its install fails.
At most one distribution fault is armed. Each fault changes the answers in this way:
| fault | the answer |
| --- | --- |
| `none` | every answer is healthy |
| `registry-http-error` | the document answers the registry status with an empty body |
| `package-http-error` | an archive answers the package status with an empty body |
| `checksum-mismatch` | the document states 64 zeros as every checksum |
| `invalid-archive` | an archive is `not-a-zip-archive`, and the document states its checksum |
| `truncated-response` | an archive announces its whole length and sends only the first half |
| `slow-response` | every answer waits for the release or the end of the hold |
| `slow-package-response` | only an archive answer waits, and the document answers at once |
| `malformed-registry` | the document is text that is no JSON |
The control routes of the registry are these:
| route | method | request body | answer |
| --- | --- | --- | --- |
| `mark` | GET | none | `{"mark": n}` |
| `events?since=<mark>&prefix=<path prefix>` | GET | none | `{"mark": n, "events": [event]}` |
| `fault` | GET | none | the armed fault |
| `fault` | POST | `{"fault": id, "status": n, "holdMs": n}` | the armed fault |
| `fault` | DELETE | none | the armed fault after the clear |
An event is `{"sequence", "method", "path", "receivedAtMs", "status", "responseBytes", "truncated", "fault"}`. The armed
fault is `{"fault", "registryStatus", "packageStatus", "holdMs"}`.
The emulator serves one account user with the id `air-lane-user`. A path with a trailing slash is the path without it.
| path | answer |
| --- | --- |
| `/config/JetBrainsAccount.xml` | the service configuration, with every URL on the emulator |
| `/config/JetBrainsResourceMapping.json` | `[]` |
| `/oauth2/auth` | 302 to `redirect_uri` with the code and the state |
| `/oauth2/token` | the tokens of the grant in the form body |
| `/oauth2/orgs-user-info` | a fixed token |
| `/jcp/user-management/api/ai-access-options` | the AI access options of the organization |
| `/jcp/user-management/api/org-feature-flags` | cloud tasks and AI seats on |
| `/jcp/ai-management/api/provisioning/v1/tools` | Air allowed with cloud runs |
| `/jcp/ai-management/api/provisioning/v1/gateways` | no gateway |
| `/jcp/ai-management/api/provisioning/v1/agents` | no agent |
| `/jcp/ai-management/api/provisioning/v1/acp` | the built-in registry, and custom ACP agents allowed |
| `/jcp/ai-management/api/provisioning/v1/mcp` | 404 |
| `/jcp/repo-connections/tokens/state/meta` | the repository access, by default read and write for every repository |
| `/jcp/repo-connections/authorize` | the address of the page of the provider |
| `/vcs-provider/authorize` | the page of the provider, which grants the access and redirects to the IDE |
| `/lservice/rpc/obtainAgreement.action` | 404: the account has no agreement document |
| `/lservice/rpc/fetchData.action` | 404: the account has no revocation list and no block list |
The control routes of the emulator are these:
| route | method | request body | answer |
| --- | --- | --- | --- |
| `record` | GET | none | the record |
| `record` | DELETE | none | the record, then the record is cleared |
| `spawner` | GET | none | the spawner record |
| `spawner` | DELETE | none | the spawner record, then the spawner record is cleared |
| `spawner/fail` | POST | `{"count": n, "status": n}` | the spawner record |
| `repository-access` | POST | `{"access": "granted"}`, or `authorizationRequired`, or `checkFailed` | the access |
The record is `{"discoveries": n, "served": [request], "unexpected": [request]}`, and a request is `METHOD target`. The
spawner record is `{"agentKey", "dials": [dial], "deleted": [id], "failNext": [status]}`. A dial is
`{"index", "authorization", "outcome"}`.
The emulator serves the Agent Spawner of the JCP. A Cloud session of the IDE dials it as a WebSocket. The prologue of a
suite attaches the spawner to the Cloud agent of the suite, see
[The UI-lane Controller](../vm-lane-suite-selection/spec.md).
| request | answer |
| --- | --- |
| the WebSocket upgrade of `/jcp/agent-spawner/acp` with a bearer token | `101`, then the bridge to the control server |
| the same upgrade without a bearer token | 401 with an empty body |
| `DELETE /jcp/agent-spawner/sessions/<id>` | 204, and the spawner records the decoded id |
| any other request below `/jcp/agent-spawner/` | 501, as an unexpected request |
A command of the control server acts on the dial in this way:
| command | what the spawner does |
| --- | --- |
| `write`, `writeMalformed` | it sends the line or the bytes as one text message, then it acknowledges the command |
| `closeStdout` | it reports `stdout_closed`, acknowledges the command, and closes the dial with 1000 |
| `exit` | it reports `process_exit` with the code, acknowledges the command, closes the control connection, and closes the dial with 1001 |
| `mcpCall`, `mcpListTools` | it answers an error result, because a remote spawner offers no MCP server |
| path | answer |
| --- | --- |
| `/feedback` | a POST queues its body as one submission and gets 200; another method gets 405 |
| `/browse` | 200 with an empty body |
| any other path | 404 |
The control routes of the capture are these:
| route | method | request body | answer |
| --- | --- | --- | --- |
| `submissions` | GET | none | `{"submissions": [text]}`, the oldest first |
| `submissions` | DELETE | none | the removed submissions, in the same shape |
| `next` | POST | `{"waitMs": n}` | `{"submission": text}`, or `null` at the deadline |
The model listens on the port 31500. It answers every turn with the reply `Air UI lane Codex reply`.
The control routes of the model are these:
| route | method | answer |
| --- | --- | --- |
| `mark` | GET | `{"mark": n}` |
| `turns?since=<mark>` | GET | `{"mark": n, "turns": [turn]}` |
A turn is `{"sequence", "model", "effort", "parsed"}`. The model and the effort come from `model` and `reasoning.effort`
of the request.
The lane services have no user interface.
The tables of [Requirements](#requirements) give every route, every request body and every answer shape.
Each refusal has a code: `lane_service_bind` and `lane_package_input` at the start, and `token_refused`,
`unknown_route`, `method_not_allowed`, `bad_request` and `unknown_fault` on the control route. A dial of the Agent
Spawner ends with a close code: 1000, 1001, 1002 or 1011.

## Requirements

### Requirement: Every service: A service binds the loopback

A service MUST bind `127.0.0.1` on its given port.

#### Scenario: The port is given, 0, or in use
- **WHEN** the port is given, 0, or in use
- **THEN** a service binds `127.0.0.1` on its given port. The port 0 binds any free port.
- **AND** a service refuses a port in use with the code `lane_service_bind`
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/control/tests.rs

### Requirement: Every service: A stop frees the port

A stopped service MUST free its port and end every answer that waits.

#### Scenario: The service stops
- **WHEN** the service stops
- **THEN** a stopped service frees its port, and every answer that waits ends
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/control/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/registry/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/feedback/tests.rs

### Requirement: Every service: A service reads each body form

A service MUST read a request body with a length and in the chunked encoding.

#### Scenario: The IDE sends a body, also with `Expect: 100-continue`
- **WHEN** the IDE sends a body, also with `Expect: 100-continue`
- **THEN** a service reads a request body with a `Content-Length` or in the chunked encoding
- **AND** a service answers `Expect: 100-continue` with the interim answer before it reads the body
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/http/tests.rs

### Requirement: Every service: Each answer closes its connection

A service MUST close the connection after every answer.

#### Scenario: The service answers a request
- **WHEN** the service answers a request
- **THEN** every answer has `Connection: close`, and the service closes the connection after it. A WebSocket upgrade is
  the one exception.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/http/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/spawner/tests.rs

### Requirement: Every service: An answer body has a length

An answer body MUST have a `Content-Length`.

#### Scenario: The service answers with a body
- **WHEN** the service answers with a body
- **THEN** an answer body has a `Content-Length`. Only the event stream of the Codex mock model is chunked.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/http/tests.rs

### Requirement: Every service: A wrong request is refused

A malformed request MUST get 400.

#### Scenario: A request is malformed, or its body is too large
- **WHEN** a request is malformed, or its body is too large
- **THEN** a malformed request gets 400, and a body of more than 64 MiB gets 413
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/http/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/control/tests.rs

### Requirement: The control route: The path names the service

A control request MUST use the path `/_lane/<service>/<route>` of its service.

#### Scenario: A scenario calls a control route
- **WHEN** a scenario calls a control route
- **THEN** a control request uses the path `/_lane/<service>/<route>` on the port of that service
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/control/tests.rs

### Requirement: The control route: The token opens the route

A control request MUST carry the lane-service token.

#### Scenario: The token is right, wrong or missing
- **WHEN** the token is right, wrong or missing
- **THEN** a control request carries the lane-service token in the header `X-Air-Lane-Service-Token`
- **AND** a missing or wrong token gets 401 with the code `token_refused`. The service checks the token first.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/control/tests.rs

### Requirement: The control route: A refusal is JSON with a code

Every control answer MUST be JSON.

#### Scenario: The route, the method or the body is wrong
- **WHEN** the route, the method or the body is wrong
- **THEN** every control answer is JSON. A refusal is `{"error": {"code": ..., "message": ...}}`.
- **AND** an unknown route gets 404 `unknown_route`. A known route with another method gets 405 `method_not_allowed`.
- **AND** a body that is no valid JSON, or that has an unknown field, gets 400 `bad_request`
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/control/tests.rs

### Requirement: The control route: A control request leaves no record

A control request MUST NOT enter a record of its service.

#### Scenario: A scenario calls a control route
- **WHEN** a scenario calls a control route
- **THEN** a control request enters no record of its service
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/registry/tests.rs

### Requirement: The control route: A mark filters a list

A list with `since=<mark>` MUST hold only the later entries.

#### Scenario: The list has a mark, no mark, or a wrong one
- **WHEN** the list has a mark, no mark, or a wrong one
- **THEN** a mark is the number of entries in a record. A list with `since=<mark>` holds only the later entries.
- **AND** a list without `since` starts at the first entry. A `since` that is no whole number gets 400 `bad_request`.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/registry/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/codex/tests.rs

### Requirement: The control route: One file gives the token and the URLs

The IDE MUST read the token and the base URLs from `lane-services.json`.

#### Scenario: The file is valid, or has a wrong key, version or token
- **WHEN** the file is valid, or has a wrong key, version or token
- **THEN** the IDE reads the token and the base URL of each service from `lane-services.json`. The reader refuses a file
  with an unknown key, another schema version or an empty token. The writer of the bridge writes the same bytes as the
  lane daemon.
  [@test] plugins/air/tests/integration/contract/test/driver/AirLaneServicesClientTest.kt

### Requirement: The control route: A golden holds the answers

Each service MUST answer the recorded script with the recorded status and answer.

#### Scenario: The test sends the script
- **WHEN** the test sends the script
- **THEN** each service answers the script of the golden `testdata/lane-services/control-exchanges.json` with the
  recorded status and the recorded answer
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/tests.rs

### Requirement: The control route: One client arms the services

One client in the IDE MUST read and arm the four services.

#### Scenario: The client gets an answer, a refusal or no answer in time
- **WHEN** the client gets an answer, a refusal or no answer in time
- **THEN** one client in the IDE reads and arms the four services. It decodes every recorded answer of the golden, and
  its refusal names the service, the status and the code. A wait of the client fails at its deadline and names the wait.
  [@test] plugins/air/tests/integration/contract/test/driver/AirLaneServicesClientTest.kt

### Requirement: The fake ACP registry: A golden holds the document

The registry document of the fixture inputs MUST be the golden document.

#### Scenario: The registry serves the fixture inputs
- **WHEN** the registry serves the fixture inputs
- **THEN** the registry document of the fixture inputs is the golden `testdata/lane-services/registry.json`
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/registry/tests.rs

### Requirement: The fake ACP registry: A document states each checksum

The document MUST state the lowercase hex SHA-256 of each archive.

#### Scenario: The IDE reads the document
- **WHEN** the IDE reads the document
- **THEN** the `sha256` of an archive in the document is the lowercase hex SHA-256 of the archive bytes
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/registry/tests.rs

### Requirement: The fake ACP registry: The archive holds the fake agent

The archive MUST hold the fake agent of the guest as `bin/acp-fake-agent`.

#### Scenario: The IDE installs the agent
- **WHEN** the IDE installs the agent
- **THEN** the archive holds the fake agent of the guest as `bin/acp-fake-agent`. The manifest runs
  `./bin/acp-fake-agent` with no argument, and the installer of the IDE makes it executable.
  [@test] community/tools/vm/crates/avl-guest/src/lane/package/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/registry/tests.rs

### Requirement: The fake ACP registry: A new package shows at once

The registry MUST serve a changed package from the next request on.

#### Scenario: The fake agent changes, or stays the same
- **WHEN** the fake agent changes, or stays the same
- **THEN** the registry serves a new package of a changed fake agent from the next request on. The document then states
  the checksum of the new archive. The same package again changes nothing.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/registry/tests.rs (`a_replaced_package_is_named_by_the_document_and_served`)

### Requirement: The fake ACP registry: The same binary gives the same bytes

Every entry MUST be stored without compression at the time 0.

#### Scenario: The registry packs one binary twice
- **WHEN** the registry packs one binary twice
- **THEN** every entry is stored without compression at the time 0, with no file attributes, so the same binary gives
  the same bytes
  [@test] community/tools/vm/crates/avl-guest/src/lane/package/tests.rs

### Requirement: The fake ACP registry: A wrong package input is refused

A relative `java` path or an unreadable jar MUST be refused with `lane_package_input`.

#### Scenario: The input is wrong
- **WHEN** the input is wrong
- **THEN** a relative `java` path or an unreadable jar is refused with the code `lane_package_input`
  [@test] community/tools/vm/crates/avl-guest/src/lane/package/tests.rs

### Requirement: The fake ACP registry: The package variables come first

A manifest environment MUST start with the two package variables.

#### Scenario: The agent sets one of the variables
- **WHEN** the agent sets one of the variables
- **THEN** a manifest environment starts with the two package variables. An agent value of one of them replaces it in
  place.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/registry/tests.rs

### Requirement: The fake ACP registry: An unknown platform gets 404

An unknown platform MUST get 404 with an empty body.

#### Scenario: The IDE asks for another platform
- **WHEN** the IDE asks for another platform
- **THEN** an unknown platform gets 404 with an empty body
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/registry/tests.rs

### Requirement: The fake ACP registry: A fault changes the answers

Each fault MUST give the answers of the table.

#### Scenario: A scenario arms a fault
- **WHEN** a scenario arms a fault
- **THEN** each fault gives the answers of the table
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/registry/tests.rs

### Requirement: The fake ACP registry: An answer enters the log

The registry MUST log a request when it sends the answer.

#### Scenario: An answer is held and released
- **WHEN** an answer is held and released
- **THEN** the registry logs a request when it sends the answer. A held request has no event before its release.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/registry/tests.rs

### Requirement: The fake ACP registry: A prefix filters the events

The `prefix` parameter MUST keep only the events whose path starts with it.

#### Scenario: A scenario reads the events of one path
- **WHEN** a scenario reads the events of one path
- **THEN** the `prefix` parameter keeps only the events whose path starts with it
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/registry/tests.rs

### Requirement: The fake ACP registry: A hold ends in full

A held answer MUST answer in full when its hold ends.

#### Scenario: The scenario releases the hold, or its time ends
- **WHEN** the scenario releases the hold, or its time ends
- **THEN** a hold is the fault `slow-package-response` with a `holdMs`. The DELETE releases every held answer.
- **AND** a hold that ends without a release still answers in full
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/registry/tests.rs

### Requirement: The fake ACP registry: A status is for the error faults

`status` MUST apply only to the two HTTP error faults.

#### Scenario: A fault has a status, or takes the default
- **WHEN** a fault has a status, or takes the default
- **THEN** `status` applies only to the two HTTP error faults. Their defaults are 503 for the registry and 404 for a
  package.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/registry/tests.rs

### Requirement: The fake ACP registry: A hold is for the slow faults

`holdMs` MUST apply only to the two slow faults.

#### Scenario: A fault has a hold, or takes the default
- **WHEN** a fault has a hold, or takes the default
- **THEN** `holdMs` applies only to the two slow faults. It is 1 to 600000, and the default is 30000.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/registry/tests.rs

### Requirement: The fake ACP registry: A POST arms the whole fault

Each POST MUST arm the whole fault.

#### Scenario: The body leaves an option out
- **WHEN** the body leaves an option out
- **THEN** each POST arms the whole fault. An option that the body leaves out takes its default.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/registry/tests.rs

### Requirement: The fake ACP registry: An unknown fault is refused

An unknown fault MUST get 400 `unknown_fault`.

#### Scenario: The scenario arms an unknown fault
- **WHEN** the scenario arms an unknown fault
- **THEN** an unknown fault gets 400 `unknown_fault`. The message lists every fault id.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/registry/tests.rs

### Requirement: The JetBrains Cloud emulator: The configuration names the emulator

The configuration MUST name the emulator for every account URL.

#### Scenario: The IDE reads the configuration and the launch properties
- **WHEN** the IDE reads the configuration and the launch properties
- **THEN** the configuration names the emulator for every account URL and as the JCP URL
- **AND** the emulator states three launch properties. They name the configuration and the resource mapping.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/tests.rs

### Requirement: The JetBrains Cloud emulator: A login redirects with a code

The login redirect MUST carry the code and the state.

#### Scenario: The IDE signs in, with or without a redirect
- **WHEN** the IDE signs in, with or without a redirect
- **THEN** the login redirect carries the code `air-lane-authorization-code` and the state as a form value
- **AND** a login without `redirect_uri` gets 500
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/tests.rs

### Requirement: The JetBrains Cloud emulator: A grant answers its token

Each grant MUST answer its own token.

#### Scenario: The IDE uses the `authorization_code` grant or another one
- **WHEN** the IDE uses the `authorization_code` grant or another one
- **THEN** the `authorization_code` grant answers an unsigned id token. Its issuer is the base URL of the emulator.
- **AND** another grant answers the access token `air-lane-<audience>`, or `air-lane-token` without an audience
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/tests.rs

### Requirement: The JetBrains Cloud emulator: A discovery has a fixed answer

The emulator MUST answer the discovery, the provisioning and the agreement routes.

#### Scenario: The IDE signs in and reads its terms
- **WHEN** the IDE signs in and reads its terms
- **THEN** the AI access discovery answers one cloud workspace or no option, as the lane states the organization
- **AND** the ACP provisioning answers a blank registry and `allowAcpAgentManagement` true. A lane agent is a custom ACP
  agent, so its session keeps running after the sign-in to the workspace.
- **AND** the MCP provisioning answers 404 with an empty body. The record lists it as a served request.
- **AND** the agreement routes answer 404 with an empty body. The IDE reads the AI terms there. Five minutes after its
  start, the IDE also updates its privacy policy there. The record lists each of these requests as served.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/tests.rs

### Requirement: The JetBrains Cloud emulator: An unserved path gets 501

Any other path MUST get 501.

#### Scenario: The IDE asks for an unserved path
- **WHEN** the IDE asks for an unserved path
- **THEN** any other path gets 501 with the text `the Air lane emulates no <target>`
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/tests.rs

### Requirement: The JetBrains Cloud emulator: A scenario blocks the repository access

The route `repository-access` MUST set the answer of each later access check.

#### Scenario: A scenario arms the access
- **WHEN** a scenario sets the access to `authorizationRequired`
- **THEN** each access check answers `AUTH_REQUIRED` of the provider `github`, until the next change
- **AND** the access `checkFailed` gives each access check 500
- **AND** the page of the provider grants the access and redirects to the return address of the IDE
- **AND** the state reset of a scenario grants the access again
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/tests.rs (`the_repository_access_answers_the_armed_state_until_the_clear`)
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/tests.rs (`the_page_of_the_provider_grants_the_access_and_returns_to_the_ide`)

### Requirement: The JetBrains Cloud emulator: A record keeps the arrival order

The record MUST list each request in the arrival order.

#### Scenario: A scenario reads and clears the record
- **WHEN** a scenario reads and clears the record
- **THEN** the record counts each AI access discovery and lists each JCP request and each agreement request in arrival
  order
- **AND** the record lists each request that got 501 in arrival order
- **AND** the clear of `record` keeps the spawner record. The state reset of a scenario clears both records.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/tests.rs
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/spawner/tests.rs

### Requirement: The JetBrains Cloud emulator: A forced failure has limits

`spawner/fail` MUST take a count of 1 to 100 and a status of 400 to 599.

#### Scenario: A scenario forces a failure
- **WHEN** a scenario forces a failure
- **THEN** `spawner/fail` takes a count of 1 to 100 and a status of 400 to 599. The default status is 401.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/spawner/tests.rs

### Requirement: The Agent Spawner: An upgrade follows the RFC

The `101` answer MUST have the accept key of RFC 6455.

#### Scenario: The IDE dials the spawner
- **WHEN** the IDE dials the spawner
- **THEN** the `101` answer has the accept key of RFC 6455. No extension or subprotocol is accepted.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/spawner/tests.rs
  [@test] community/tools/vm/crates/avl-control/src/websocket/tests.rs

### Requirement: The Agent Spawner: The spawner needs a token

The spawner MUST check only that a bearer token is present.

#### Scenario: The dial has a token
- **WHEN** the dial has a token
- **THEN** the spawner checks only that a bearer token is present. It does not check the value.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/spawner/tests.rs

### Requirement: The Agent Spawner: A forced status answers a dial

A forced status MUST answer the next dial instead of the upgrade.

#### Scenario: A scenario forced a status
- **WHEN** a scenario forced a status
- **THEN** a forced status answers the next dial instead of the upgrade. It also answers a dial without a token.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/spawner/tests.rs

### Requirement: The Agent Spawner: The spawner lists each dial

The spawner MUST list each dial in the arrival order.

#### Scenario: The IDE dials several times
- **WHEN** the IDE dials several times
- **THEN** the spawner lists each dial in arrival order with its index, its `Authorization` header and its outcome
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/spawner/tests.rs

### Requirement: The Agent Spawner: A dial is an agent process

An accepted dial MUST connect to the control server as one agent process.

#### Scenario: The dial is accepted, and the IDE sends a message
- **WHEN** the dial is accepted, and the IDE sends a message
- **THEN** an accepted dial connects to the control server in the IDE as one agent process of the attached key
- **AND** each text message of the dial reaches the control server as the next `inbound` frame
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/spawner/tests.rs

### Requirement: The Agent Spawner: A command acts on the dial

Each command MUST have the effect of the table.

#### Scenario: The control server sends a command
- **WHEN** the control server sends a command
- **THEN** each command has the effect of the table
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/spawner/tests.rs

### Requirement: The Agent Spawner: An end closes both connections

The end of a dial or of its process MUST close both connections.

#### Scenario: The dial ends, or the process exits
- **WHEN** the dial ends, or the process exits
- **THEN** the end of a dial before an exit reports `stdin_eof`. Then the spawner closes the control connection.
- **AND** an exit closes the control connection at once. The dial then waits at most 2 s for the answer of the IDE to
  its close. Then the connection of the dial ends, also without the answer.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/spawner/tests.rs

### Requirement: The Agent Spawner: A refused dial closes with 1011

A dial without its control connection MUST close with 1011.

#### Scenario: The dial is early, refused, or loses the connection
- **WHEN** the dial is early, refused, or loses the connection
- **THEN** a dial before the attach closes with 1011. So does a dial that the control server refuses.
- **AND** a control connection that ends first closes the dial with 1011. So does a command of another identity.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/spawner/tests.rs

### Requirement: The Agent Spawner: A frame follows the protocol

A frame that breaks the protocol MUST close the dial with 1002.

#### Scenario: The IDE sends a ping, a large message or a wrong frame
- **WHEN** the IDE sends a ping, a large message or a wrong frame
- **THEN** a ping of the dial gets a pong with the same payload. A message is at most 16 MiB.
- **AND** a frame that breaks the protocol closes the dial with 1002
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/spawner/tests.rs
  [@test] community/tools/vm/crates/avl-control/src/websocket/tests.rs

### Requirement: The Agent Spawner: A stop ends the dials

A stopped emulator MUST end every open dial and its control connection.

#### Scenario: The emulator stops
- **WHEN** the emulator stops
- **THEN** a stopped emulator ends every open dial and its control connection
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/cloud/spawner/tests.rs

### Requirement: The feedback capture: A submission is its text

A submission MUST enter the queue as its text.

#### Scenario: The IDE sends a report
- **WHEN** the IDE sends a report
- **THEN** a submission with a length or in the chunked encoding enters the queue as its text
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/feedback/tests.rs

### Requirement: The feedback capture: The capture states its properties

The capture MUST state three launch properties.

#### Scenario: The lane starts the IDE
- **WHEN** the lane starts the IDE
- **THEN** the capture states three launch properties: the bundle link, the logs link and the submission URL
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/feedback/tests.rs

### Requirement: The feedback capture: A wait has a limit

`next` MUST take the oldest submission or wait at most `waitMs`.

#### Scenario: The queue is empty, the wait is too long, or the service stops
- **WHEN** the queue is empty, the wait is too long, or the service stops
- **THEN** `next` takes the oldest submission. When the queue is empty, it waits at most `waitMs` for one.
- **AND** a `waitMs` of more than 300000 gets 400 `bad_request`
- **AND** a stop of the service ends a waiting `next` with a `null` submission
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/feedback/tests.rs

### Requirement: The Codex mock model: A response is an event stream

A POST to `/v1/responses` MUST answer a chunked event stream.

#### Scenario: Codex starts a turn
- **WHEN** Codex starts a turn
- **THEN** a POST to `/v1/responses` answers a chunked `text/event-stream` with `Cache-Control: no-cache`
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/codex/tests.rs

### Requirement: The Codex mock model: A golden holds the stream

The event stream of a turn MUST be the golden stream.

#### Scenario: Codex starts a turn
- **WHEN** Codex starts a turn
- **THEN** the event stream of a turn is the golden `testdata/lane-services/codex-completed-reply.sse`
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/codex/tests.rs

### Requirement: The Codex mock model: The backend tests use the same stream

The mock server of the backend tests MUST answer the same golden stream.

#### Scenario: A backend test starts a turn
- **WHEN** a backend test starts a turn
- **THEN** the mock server of the backend tests answers the same golden event stream
  [@test] plugins/air/frontback/cli/tests/codex/MockResponsesServerLaneGoldenTest.kt

### Requirement: The Codex mock model: A title request is no turn

A title request MUST NOT be a turn.

#### Scenario: Codex asks for a title
- **WHEN** Codex asks for a title
- **THEN** a title request gets the message `{"title":"Mock session"}` and is not a turn
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/codex/tests.rs

### Requirement: The Codex mock model: One model is listed

A GET of `/v1/models` MUST list the model `mock-model`.

#### Scenario: Codex asks for the models
- **WHEN** Codex asks for the models
- **THEN** a GET of `/v1/models` lists the model `mock-model`. Another method gets 405.
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/codex/tests.rs

### Requirement: The Codex mock model: The port is free of the others

The port 31500 MUST NOT be a port of another service.

#### Scenario: The lane starts the services
- **WHEN** the lane starts the services
- **THEN** the port 31500 is not the bridge port, not in the emulator range and below 32768
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/codex/tests.rs

### Requirement: The Codex mock model: A turn names its model

A turn MUST name the model and the effort of its request.

#### Scenario: A request leaves a value out, or is no JSON object
- **WHEN** a request leaves a value out, or is no JSON object
- **THEN** a turn names the model and the effort of its request. A value that the request leaves out is `null`.
- **AND** a request body that is no JSON object is a turn with `parsed` false
  [@test] community/tools/vm/crates/avl-guest/src/lane/services/codex/tests.rs

## Testing / Local Run

Rewrite a golden with `UPDATE_EXPECT=1 cargo test -p avl-guest` in `community/tools/vm`. The tests of
`AirLaneServicesClientTest` read the golden of the control exchanges. Run them after a rewrite.

## Open Questions / Risks

None.

## References

- [The lane IDE runs closed under the guest agent, and the HTTP bridge is the only way in](../../../../../../plugins/air/openspec/changes/archive/2026-10-09-the-lane-ide-is-a-closed-process-that-the-http-bridge-reaches/design.md)
- [The UI-lane Controller](../vm-lane-suite-selection/spec.md)
