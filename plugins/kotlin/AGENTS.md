# Kotlin Plugin

## Inspections

Before you write, change, or review an inspection, read [Code insight: Inspections](docs/fir-ide/architecture/code-insights.md#inspections).
It covers the base class, registration, descriptions, messages, tests, and the quality checklist.

Apply the quality checklist to each new inspection and to each fix of an inspection.
Add a negative test for each checklist category that applies.

## Quick fixes

Before you write, change, or review a quick fix for a compiler diagnostic, read [Code insight: Quick Fixes](docs/fir-ide/architecture/code-insights.md#quick-fixes).
It covers the factory, the action, registration, tests, test data generation, and the quality checklist.

## Other code insight

For intentions, completion, and other code insight, read the other sections of [Code insight](docs/fir-ide/architecture/code-insights.md).

## Test data

Before you write test data for an inspection, a quick fix, or an intention, read [Test data coverage](docs/fir-ide/architecture/code-insights.md#test-data-coverage).
Plan the cases first. Reuse the Kotlin compiler tests for the same diagnostic.

## Generated tests

Generate the test classes only with the "Generate Kotlin Tests" run configuration, through the IDE MCP server.
If the MCP server is not available, or the run configuration does not start, stop the task.
Tell the user the error. The user must fix the MCP problem before the work continues.
Do not edit a generated test class by hand, and do not use a script instead.

## Fixing an issue

- An automated comment on the issue can name a cause and a test. Treat it as a lead, and read the code it points to.
- Run each new test once without the fix. Each positive test must fail. A test that passes without the fix is a negative test.
- When you change shared code, for example `code-insight/utils` or the Change Signature usages, run the tests of each user of the changed code.
- In the report to the user, give the cause, the fix, the test results, and the cases that you left out with the reason.

## Commit messages

These rules override the `commits` skill for a change in the Kotlin plugin.

Use this subject format for a change with a ticket: `KTIJ-XXX [kotlin] <Verb> <what>`.
For example: `KTIJ-41252 [kotlin] Fix Kotlin Multiplatform detection in Gradle build script changes`.

- Put the `[kotlin]` tag after the ticket id.
- Start the description with a verb for the action: "Fix" for a bug, "Support" for a new case, "Report" for a new inspection, "Adopt" for an adaptation.
- Do not write the subject as a statement of the new behavior, such as "The inspection skips X".
- Keep the subject on one line.

Keep the body short, or leave it out:
- Write one to three sentences that say why the change is necessary.
- Leave out the body when it only repeats the subject.
- Do not put implementation details, test lists, test runs, or check results in the body. Give them in the report to the user.

Commit the fix, its test data, and the generated test classes together.
Put a follow-up change for the same ticket in a separate commit with the same ticket id.
