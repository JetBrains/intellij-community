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

## Consequences

- Each spec and each design passes the sentence budgets of the kernel: 25 words for a sentence, and 20 for a
  requirement.
- The gate needs an Ultimate checkout. A community-only checkout runs only the OpenSpec CLI.
- The Safe Push check of the Terminal tests runs the gate for a change in `community/plugins/terminal`. A change of
  only the Ultimate root does not start that check.
