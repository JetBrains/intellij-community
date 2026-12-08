# Connect to a Unix socket over its own gRPC method

Status: accepted (2026-12-08)
Evidence: [IJPL-255703](https://youtrack.jetbrains.com/issue/IJPL-255703)
Code: `ConnectToUnixSocket` in `fleet/native/ijent/ijent_protobuf/src/IjentGrpcService.proto`; `connectToUnixSocket` in `EelTunnelsApi`.
Why: an agent without the feature must refuse the call, not open a TCP connection by mistake.

## Context

`EelTunnelsApi` needed the outbound Unix-socket direction. The TCP outbound direction already travels over the `ForwardLocalPort` method, whose first message carries a host and a port. `ListenOnUnixSocket` already has its own bidi method for the opposite direction.

## Decision

In the context of one gRPC service with two Unix-socket directions, facing the need for old agents to fail loudly, we chose a named `ConnectToUnixSocket` bidi method, to make an unknown method a hard `UNIMPLEMENTED` error, accepting one more method and four more messages in the protocol.

## Alternatives considered

- Reuse `ForwardLocalPort` and add a path field to its address message. Less protocol surface. An older agent ignores an unknown field and connects to `host:port`, so the caller gets a wrong connection instead of an error.
- One new method with a plain string for the failure. Smallest diff. The caller then cannot tell a missing socket from a permission problem by type, and the TCP path already maps twelve typed failures.

## Consequences

The new messages repeat the case names of `ConnectionEstablishmentResult`, plus `socket_path_not_found`. `EelConnectionError` does not change: every case maps onto an existing subtype. An IJent agent older than the change answers `UNIMPLEMENTED` to the new call.