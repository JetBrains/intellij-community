# A test of a run with a remote container has the label `remote project` in its name

## Context

A run with a remote container runs the scenarios of a run without one. On TeamCity the two kinds of run are two
builds of one Bazel target, and `AIR_LANE_REMOTE_PROJECT=1` is their only difference. A test of a lane is one case
of the JUnit XML, with the name `<testClassName>.<scenario>`. So TeamCity saw one test in both builds.

TeamCity knows a test by its name. A mute of a test with the scope of the project muted the test in both builds. The
history of the test mixed both builds. So a scenario that fails only with a remote container looked like a flaky
test of the build without one. For that reason the build with a remote container had no trigger.

[The UI-lane Controller](../../../specs/vm-lane-suite-selection/spec.md) holds the requirements, in its sections about the
JUnit XML and about a run with a remote container.
[Scenario Traces](../../../specs/vm-trace-bundle/spec.md) holds the requirement of the publish step.

## Decisions

1. **The name of each case of a run with a remote container ends with ` [remote project]`.** The class in the name
   stays the class of the suite. So a search for the source of a test by its name works as before. The label is in
   the scenario part, where TeamCity also shows the arguments of a parameterized test.
2. **The plan record of the run stream holds the label, as `caseLabel`.** The XML of `lane-run`, the XML of the
   controller, the XML of the hard stop and the TeamCity service messages all read the run stream. So one field of
   the stream gives all of them the same name. The lane writes the field when its run request holds the access to a
   remote container. That fact already decides where the project of the IDE is.
3. **Only a name for a build server has the label.** The execution of a record keeps its display name. So the run
   report, the dashboard, the journal and a trace bundle name the scenario as before. A selector of `run` stays the
   same too, and no reader of a display name changes.
4. **Every case of the iteration has the label.** That includes a prologue failure and a class that no record
   reached. Else such a case of a run with a remote container would still be the test of the other build.
5. **The publish step finds the case of a bundle with the label.** A bundle names its scenario without the label.
   The step takes the case of the XML that has the name of the scenario. Else it takes the case that is the
   scenario with a label in square brackets after it.

## Alternatives rejected

- **A mute with the scope of the two build configurations.** No change of a name. Each person and each tool that
  mutes a test must then choose that scope. The mute guide of the repository uses the scope of the project. The
  history of the test stays mixed.
- **The label in the class or in the package.** The name would then be a class that does not exist, and a search for
  the source of the test by its name finds nothing.
- **The label in the display name of each record.** One place writes it. But the run report, the dashboard, a
  selector and the join of a trace read the display name. So each of them would change or break.
- **A suite name of the XML as the label.** TeamCity shows a suite before the name of a test. The names of the tests
  of the present builds have no suite. So what TeamCity makes of the suite of a Bazel test is not known here.
- **A second Bazel target for a run with a remote container.** The target would give the tests another name only
  when the suites move to another class, and it doubles the documents of the lane.

## Consequences

- A mute of a test of the project by its old name no longer covers the build with a remote container. Each test
  that fails there needs a mute by its new name.
- The season file of a build keys a class by its simple name, as before. So the split of the lane across its
  runners does not change.
- A reader of the run stream that does not know `caseLabel` ignores it, because the field is optional.
