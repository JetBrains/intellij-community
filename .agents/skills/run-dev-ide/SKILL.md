---
name: run-dev-ide
description: Launch IntelliJ IDEA or another IDE from sources with bazel run, open a project, read its log, debug it.
---

# Run an IDE from sources

Each `DevMainKt` run configuration of `.idea/runConfigurations` has one Bazel launch target, `//build:<name>`. The name is the run configuration name in snake_case: `IDEA` is `idea`, `IDEA (air, fake services)` is `idea_air_fake_services`.

## Find the target

The list changes with the code. Do not trust a copied list. Read the current list from the checkout:

- **All targets:** `./bazel.cmd query 'kind(intellij_dev_java_launcher, //build:*)' --output=label`. In an ultimate checkout, add `@community//build:*` for the community targets.
- **Table with the source XML:** the generated file `build/dev_server_run_configurations.bzl` (ultimate) or `community/build/dev_server_run_configurations.bzl` (community). The key of a row is the target name. The comment on the row names the XML file in `.idea/runConfigurations`.
- **Search by name:** `ide search --query <product or plugin> --path build/dev_server_run_configurations.bzl`.
- **Browse:** the launch picker of the docs site in `build/docs` (`/launch`) shows each target with its command.

Do not look for a `bazel run` in the XML of a run configuration. The XML only holds the JVM flags and the modules. The generator turns it into the target.

To start a target, run `./bazel.cmd run //build:<target>` from the monorepo root. Prefix a community target with `@community` in an ultimate checkout. Plain `//build:idea` is the default for IntelliJ IDEA.

## Start it

- Work in the checkout or lease of the branch under test. Run the command from its root.
- `bazel run` stays alive while the IDE runs. Start it in the background and write the output to a file.
- Put the project path after `--`: `./bazel.cmd run //build:idea_with_devkit -- <project-dir>`.
- The first run builds the distribution and takes minutes. A later run with no source change starts at once.
- Stop only the process that you started, by its task or process ID.

## Read the log

- The IDE log is `out/dev-data/<target>/system/log/idea.log`. The line `IDE STARTED` shows that the start is complete.
- On macOS, `out/dev-data` links to `~/Library/Caches/JetBrains/MonorepoDevData/<checkout>-<hash>`. If the path under `out/` is missing, look there.
- The config and system directories keep their data between runs. To reset one target, delete `out/dev-data/<target>`.

## Debug it

Set `IJ_JAVA_OPTIONS` before the command. The IDE waits for a debugger on port 5005:

```shell
IJ_JAVA_OPTIONS='-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=localhost:5005' ./bazel.cmd run //build:idea
```

## Wrong tools

- `build/dist.cmd` measures a distribution. It does not start an IDE.
- `testing-ui` and `vm-ui-tests` start an IDE in a guest container, not on the host.
- `fleet.cmd run` starts a Fleet application, not IntelliJ IDEA.
- Do not start `DevMainKt` by hand. The target already sets the classpath and the flags.

## More

- Ultimate: `docs/IntelliJ-Platform/2_Running-and-Testing/Running-IDE.md` and `build/docs/explainers/how-a-target-starts-the-ide.md`.
- Community: the section "Running IntelliJ IDEA from the command line" of `community/README.md`.
