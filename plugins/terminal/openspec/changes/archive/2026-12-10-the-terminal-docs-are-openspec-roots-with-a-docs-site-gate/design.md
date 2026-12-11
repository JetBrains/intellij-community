# The Terminal keeps its contracts and its decisions in OpenSpec roots, and a docs-site gate checks them

## Context

The Terminal kept its knowledge in design docs of its own format under `docs/design/`. Each doc mixed the behavior,
the decisions, the limitations and the traps. Nothing checked a doc against the code. A doc also grew past the size
that an agent reads in full.

The repository has a shared format for this knowledge: the OpenSpec roots of
[`SPEC_GUIDE.md`](../../../../../../.ai/spec/SPEC_GUIDE.md) and the checks of the docs-site kernel. The rules of the
Terminal roots are in the [`config.yaml`](../../../config.yaml) of the root. The [`README.md`](../../../README.md) of
the root gives the work of a task.

## Decisions

### D1. The Terminal uses two OpenSpec roots in the shared format of the repository.

`community/plugins/terminal/openspec` holds each area with code in `community/`. `plugins/terminal/openspec` of the
Ultimate repository holds the Ultimate-only areas. A spec holds the observable behavior as tested requirements. A
design holds the rationale, and KDoc holds the mechanics.

### D2. The Terminal has its own docs site, and for now the site is only its gate.

The site config lists both roots. The gate runs the kernel checks and the OpenSpec CLI, as the gate of the build docs
site does. The site is in `plugins/terminal/docs` of the Ultimate repository, because the gate needs the declared bun
and the declared OpenSpec CLI. Revisit the pages when the team wants to read the docs in a browser.

### D3. Each decision of a design has a label D<N>, and a source comment cites the label with the change id.

A design can hold many decisions, and a label points the reader to one of them. The kernel checks the change id of a
citation, but not its label. A markdown link names the heading of the decision, and the kernel checks that anchor.
A label stays when its decision changes, and nobody reuses it. A markdown anchor changes with the heading text.

### D4. The rejected alternatives are grouped by the label of the decision that rejects them.

A flat list does not say which decision an alternative belongs to. The group keeps the four sections of a design.

### D5. An archived change keeps only `.openspec.yaml` and `design.md`.

The specs and git keep the proposal, the tasks and the deltas. So the archive grows only with the decisions.

### D6. Each Kotlin or Java target of a spec has a backlink to the spec.

An agent that reads the code then finds the contract of the code. The kernel checks that the path of each backlink
exists. No check finds a target without a backlink, so the review of a change checks that.

### D7. The research and the reviews stay in folders that git ignores, and the plan is the `tasks.md` of the change.

A research often serves more than one change, so it lives longer than a change. A review helps only until its findings
are fixed. Both can hold internal content, and `community/` is public. Before the archive, each durable fact moves
to a spec, the design, a KDoc or the commit message.

### D8. An area with a design doc in the old format keeps that doc until its own migration.

A migration needs a review of the requirements and their tests, so it is a task of its own. Until then, a change of
the area keeps its design doc current.

### D9. A change of several commits archives in its own last commit, and a change of one commit archives in it.

An intermediate commit can hold the active change, and the push holds the archive. So `master` has no active change
after a push. The archive commit of a change of several commits holds only the specs, the backlinks and the archived
design. A reviewer then reads the change of the contract apart from the code.

### D10. A Terminal change adds no copy-paste clone, and `code-gates.cmd --changed` checks the change before each commit.

An agent often writes code again that the Terminal already has. The check fails only on a clone with a line of the
change, so a change refactors only the places that it touches. The goal is not to remove the 270 older clones of the
community part. The settings are those of Air: an exact match of 50 tokens and 5 lines.
[`docs/commit.md`](../../../../docs/commit.md) gives the commands.

### D11. The community part and the Ultimate part each have a config, and the Ultimate config also scans the community part.

The community config names no path outside `community/`, because `community/` is public. Each check reads only the
change under the directory of its config. The Ultimate check then finds an Ultimate copy of community code.

### D12. A copy in the New Terminal or the Classic terminal stays with a marker, not with an ignore entry of its path.

About 30 clones are copies between the Reworked terminal and the New Terminal. The package `block` also holds
`block.reworked` and classes that the Reworked terminal imports, so an ignore of its path hides live code. The copy
goes away with its implementation.

### D13. A test that states its expected value in full can keep a copy with a marker.

161 of the older clones are in the tests, and many are expected values that a test states by hand. A helper that
builds them hides the expectation from the reader of the test.

### D14. The checks before a commit and the commit message are in `docs/commit.md`, and `AGENTS.md` links it.

Each session reads `AGENTS.md` in full. A rule of one step goes to the doc of that step, so `AGENTS.md` stays short.

## Alternatives rejected

- **D1:**
  - **A design doc of our own format for each area.** It has no check, and a size limit splits it anyway.
  - **Decision records alone, in the format of Nygard or MADR.** They keep the rationale, but they state no tested
    contract and have no change workflow.
  - **One design for each area that each change edits.** The other roots keep one design for each change, and each
    edit of a long design is hard to review.
- **D2:**
  - **The docs site of another plugin checks our roots.** Another team owns that site, its topics and its gate.
  - **A test of our own that reads the test links of the specs.** It checks only the test links, and it copies a rule
    of the kernel.
- **D3:**
  - **A citation of the whole design only.** A design with many decisions then gives the reader no entry point.
  - **The number of a list item.** A number moves when an earlier item goes away.
- **D5:**
  - **The whole change in the archive.** Its proposal, its tasks and its deltas repeat the specs and git.
- **D6:**
  - **The targets of a spec only.** An agent that reads the code does not see the targets.
- **D7:**
  - **The research and the review as files of the change, deleted by the archive.** A research lives longer than
    one change, and an intermediate commit in `community/` makes it public.
  - **A plan in a folder that git ignores.** The plan then exists twice: in that folder and in `tasks.md`.
- **D9:**
  - **The archive in the last commit of the code, as `SPEC_GUIDE.md` says.** The rewrite of the specs and the
    deletion of the change then hide the code of the last step.
  - **The research and the plan in `master`.** The other developers rarely need them, and an agent can follow a stale
    plan.

- **D10:**
  - **A Claude Code hook after each turn.** Only Claude Code runs it, so other agents skip it. A hook also runs in the
    middle of a refactor.
  - **A gate on all clones in a Bazel test on CI, as Air has.** Air has no clone. The Terminal gate fails on each
    older clone until a full burn-down.
  - **A baseline of the older clones from a base revision.** `--baseline-from-ref` of jscpd makes a git worktree of
    the whole checkout.
  - **The similarity and the semantic scans as the gate.** They give many pairs of one shape. The copy lint of the
    `duplicate-and-dead-code` skill runs them before a review.
- **D11:**
  - **One config in the Ultimate part only.** A checkout of the public repository then has no check.
- **D12:**
  - **An ignore of the path of the package `block`.** It also hides `block.reworked` and the classes that the
    Reworked terminal imports.
- **D14:**
  - **The rules in `AGENTS.md`.** The file grows with each rule of one step.

## Consequences

- Each spec and each design passes the sentence budgets of the kernel: 25 words for a sentence, and 20 for a
  requirement.
- The gate needs an Ultimate checkout. A community-only checkout runs only the OpenSpec CLI.
- The Safe Push check of the Terminal tests runs the gate. The [`README.md`](../../../README.md) of the root says which
  changes start that check.
- The check without `--changed` fails on the older clones. Only the check of a change is a rule, and no CI build runs
  it. A CI gate needs a burn-down of the older clones first.
- No check reads a change of `remote-dev/terminal` or `remote-dev/cwm-guest/plugins/terminal`, because a check reads
  only the change under the directory of its config.
- The shell integration scripts stay out of the scan. The scripts of the New Terminal and of the Reworked terminal are
  copies by design.
