# A run with a remote container does not run the scenarios of the remote project skip list

## Context

`lane-run` reruns a failed scenario once, and only when at most 3 scenarios and suite prologues of the run failed.
More failures are a break of the product and not a flake.

The TeamCity build of the lane `ui` with a remote container has 40 scenarios that fail in each build. Each cause is a
part of Air that does not work yet with a project in a remote container. Each of these tests has a TeamCity mute, so
the build is green. But a mute does not stop a scenario: the scenario runs, fails, and counts as a failure of the run.
The two runners of one build counted 12 and 28 failures, so neither reran a scenario. One flake then makes the build
red: 4 of the first 10 builds were red. Of 24 builds without a remote container in the same hours, 1 was red. The
failed scenarios also took about 16 of the 24 minutes of one runner.

[The UI-lane Controller](../../../specs/vm-lane-suite-selection/spec.md) holds the requirements, in its section about a
run with a remote container.

## Decisions

1. **A file in the repository names the scenarios that a run with a remote container does not run.** It is
   `remote-project-skips.tsv` at the root of the lane documents, beside the flow vocabulary file. So the list
   travels to the lane daemon in the jar that the daemon already reads, and a change of the list has a review. The
   controller and `lane-run` get the same list.
2. **A person writes the file, and a comment at its top says how.** A line names a scenario as a selector does, and
   gives a reason that starts with the issue of the cause. The scenarios stay in the generated suite documents as
   they are, because a run without a remote container runs each of them.
3. **Only a scenario that fails in each run is in the list.** A scenario that fails in some runs keeps its mute. The
   rerun covers it, and its runs still show when it stops to fail.
4. **The run reports each listed scenario as skipped.** The run stream holds a `testSkipped` record with the reason
   of the line. So TeamCity shows the test as ignored with its issue, and the test does not vanish from the build.
   The plan record names only the scenarios that run, so the progress of the build counts to its real total.
5. **A suite whose scenarios are all in the list does not run.** Its prologue would launch an IDE of a variant, or
   install an agent, for no scenario.
6. **The list applies after the runner split.** The split then gives each suite to the same runner as before, and
   each runner reports the skipped scenarios of its own share once.
7. **A list that cannot be read refuses the run.** A list that silently holds no line would run the scenarios again,
   and the build would lose its reruns with no notice.
8. **A test holds the committed list to the committed suite documents.** A line of a renamed or a removed scenario
   fails that test. A reason that names no issue fails it too.
9. **A suite that loses a scenario to the list keeps the vocabulary check of its whole document.** The vocabulary
   of a document states the ids of each of its scenarios. A check of the kept scenarios alone would refuse the
   suite. The program runner has this rule for each selection that removes a scenario.

## Alternatives rejected

- **A larger limit of failures.** A limit above 40 would rerun each of the 40 scenarios, which adds their time
  again. It would also rerun the scenarios of a real break.
- **Failures that the rerun policy does not count.** The policy would still need the list of the scenarios. The
  scenarios would still run and take their time.
- **A field of the scenario in its suite document.** The generator writes the suite documents from the flow catalog.
  A new field needs a change of the catalog, of the schema and of each generated document, for a state that is
  temporary.
- **A read of the TeamCity mutes by `lane-run`.** A run would then depend on the build server, and a run on a
  developer host would differ from the build.
- **A selector that names a listed scenario runs it.** A person who checks a fix removes the line first, which the
  change with the fix does anyway.

## Consequences

- The TeamCity mutes of the listed scenarios cover no failure any more, and they can be removed.
- A listed scenario gives no signal with a remote container until its line is removed. The issue in its reason is
  the only reminder.
- A fix of a cause removes the lines of that cause in the same change. The Safe Push of the change then runs the
  scenarios with a remote container.
- A plan of `lane-run --plan-only` with `AIR_LANE_REMOTE_PROJECT=1` leaves the listed scenarios out too.
