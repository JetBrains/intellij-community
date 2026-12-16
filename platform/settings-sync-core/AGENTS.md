# Settings Sync Core

## Specifications

- Before changing behavior, read the spec that lists the changed files in `targets`.
- Update the owning spec in the same commit when observable behavior changes.
- Place `[@test]` links next to the requirements they verify.
- Follow `community/.ai/spec/SPEC_GUIDE.md` and the writing rules in the root `AGENTS.md`.
- `SettingsSyncDocsTest` checks the links in `spec/`, `adr/`, source files and this file. It also checks ADR names, ids,
  chains and status.

## Decision records

- Store decisions and their reasons in `adr/`. Follow [the settings v2 ADR rules](../settings.v2/AGENTS.md#decision-records).
- From this module root, create a record with `../settings.v2/adr/new-adr.sh "<decision as a sentence>" adr`.