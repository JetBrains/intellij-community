# AGENTS.md

## Rules for Kotlin Build Scripts

Keep Kotlin build scripts as thin wrappers.
Put distribution logic and its tests in `community/build/dist-tools`.
This logic includes signing retries, caching, and archive or installer manipulation.
Invoke this logic via `dist-installer`.
Do not generate `.sh` or `.cmd` helper scripts.
Do not add heavy Kotlin unit tests for distribution primitives.
Refer to `community/build/dist-tools/README.md` for details.
