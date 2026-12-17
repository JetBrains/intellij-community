# dist-tools: agent rules

Read [`README.md`](README.md) first. Read [Rust Code Style](../../.agents/skills/code-style/references/rust/rust.md) for the
idioms: the error model, the command line, the crate rule, the subset rule, the test layout, the lints and the banned
methods. These rules apply to this workspace and to the Bazel-only targets under `build/dist-tools` in the ultimate
root (`zkm-scramble` and `plan-corpus`).

- **Name no implementation language in a spec or in the guide.** Write "the packer", "the composer", "the collector"
  and "the descriptor writer". The language belongs in the ADRs only.
- **Pass the gates.** Run `./bazel.cmd test @community//build/dist-tools/... //build/dist-tools/...` from the
  ultimate root, then `./bazel.cmd test //build/dist-tools/...` in `community/`. They hold the frozen jar digests of
  `jarpack`. After a change that can move a composed byte, compare the fingerprint and run `./build/dist.cmd snapshot
  diff`, as the README states. The clippy tests of the community crates run only
  there: the clippy aspect skips a target of an external repository.
- **Treat a closure change as a choice.** A new crate in the `closure.txt` of an action tool reruns every action of
  that tool at each change of the crate. State the reason in the commit message, and regenerate the file with the
  commands of the README. [Every dist tool is a Rust binary, and a crate boundary follows a re-key domain](../../../build/openspec/changes/archive/2026-10-01-every-dist-tool-is-a-rust-binary/design.md)
  records the crate rule.
- **Refresh the Bazel lockfiles after a change of `Cargo.lock`.** Run the two commands of the README, in `community/`
  and in the ultimate root.
- **Pass the Windows gate after a change of file-system code.** Run the two `clippy-windows-*` tests and the
  cross-target `cargo clippy` of the README section "The Windows gate". They lint the `cfg(windows)` code from a macOS
  or Linux host. No test runs on Windows.
- **Keep clippy clean.** `cargo clippy --all-targets` must print no warning in this directory before a commit. The
  policy is `community/build/rust-tools/lints.toml`. Change it there, run `bun community/build/rust-tools/sync.mjs`,
  then run it again with `--check`.
- **Run cargo in the workspace directory, never with `--manifest-path` from elsewhere.** Cargo reads
  `.cargo/config.toml` from the current directory, not from the manifest. Run from the ultimate root, it misses the
  `target-dir` and writes `target/` into the workspace, and `git add -A` committed that once. `.gitignore` of this
  workspace now ignores `target/`.
