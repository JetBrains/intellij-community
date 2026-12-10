"""The code gates of a system of the repository: `code_gates`, and the three tests that it declares.

- `jscpd_test` fails on a copy-paste clone. It runs the binary of this package with the pinned jscpd of
  `//tools:jscpd`, and the binary writes a JUnit report with three cases. The third case fails on a Rust test file
  of more than 1000 lines.
- `accio_unused_test` fails on a declaration that nothing uses. It runs the same binary, which runs
  `community/tools/accio.cmd` of the checkout, and writes a JUnit report with a case that fails when accio gives no
  complete answer and a failed case for each declaration that accio lists. The flag `//tools/jscpd-test:unused` turns
  it on; it is off by default.
- `accio_check_test` fails on each violation of the rules file of the repository, `.accio/rules.toml`. It runs the same
  binary, which runs `accio check` over the directory of the system. It writes a JUnit report in the form of a Rust
  test: the case `answer_is_complete` fails when accio gives no complete answer on a full index, and each file and rule
  with violations is a failed case. It has the tag `manual`, so only its label or `code-gates.cmd` runs it.

All read the facts file of the system, `code-gates.json` (`src/facts.rs`), when `facts` names it: the guide sentences,
the scope of the unused test, and the closure and the gate of the CI index. `community/tools/code-gates.cmd` runs the same binary on
the command line with the same file, and with no Bazel.

An accio test reads the index home of the user by default. On CI, `code-gates.cmd <system> --index` first builds one
index in the `ACCIO_HOME` of the build, and the Bazel step passes `--test_env=ACCIO_HOME=<home>` and
`--test_env=ACCIO_GATE_INDEX=prebuilt`. The step also passes the `CARGO_HOME` and the `RUST_SRC_PATH` of the index
build, because accio opens an index with the library environment of its process. The test then reads that index and
builds none. The runner itself sets `ACCIO_CLOSURE` and `ACCIO_GATE` from the facts file for each accio command of that
index, so the step passes neither. The module documentation of
`src/main.rs`, `src/unused.rs`, `src/check.rs`, `src/accio.rs`, `src/index.rs` and `src/cli.rs` describes the runs.
"""

# A `Label` resolves each target in the community module, so a caller of another module gets the same files.
_RUNNER = Label("//tools/jscpd-test:runner")
_JSCPD = Label("//tools:jscpd")
_ACCIO = Label("//tools:accio.cmd")
_UNUSED_ON = Label("//tools/jscpd-test:unused_on")

# The variables that an accio test takes from the environment of the client: the index home of accio and the cache of
# the wrapper live under the home of the user, and the wrapper looks for a newer accio on the PATH. `ACCIO_GATE_INDEX`
# selects the prebuilt index of CI. accio opens an index with the library environment of its process, so a query sees
# the `CARGO_HOME` and the `RUST_SRC_PATH` that built the index.
_ACCIO_INHERITED_ENVIRONMENT = [
    "ACCIO_GATE_INDEX",
    "ACCIO_HOME",
    "CARGO_HOME",
    "HOME",
    "LOCALAPPDATA",
    "PATH",
    "RUST_SRC_PATH",
    "TMPDIR",
    "USERPROFILE",
    "XDG_CACHE_HOME",
]

def _repository_path(file):
    """The path of a file inside its repository, which the runner strips from the resolved path to find the root."""
    if file.short_path.startswith("../"):
        return file.short_path.split("/", 2)[2]
    return file.short_path

def _rlocation_path(ctx, file):
    """The runfiles path of a file, which is what the runfiles library of the runner resolves."""
    if file.short_path.startswith("../"):
        return file.short_path[len("../"):]
    return ctx.workspace_name + "/" + file.short_path

def _runner_executable(ctx):
    """The executable of a test: a link to the runner.

    Bazel requires the executable of a target to be an output of that target, so the runner is symlinked. The
    extension of the runner carries the `.exe` suffix that Windows needs.
    """
    runner = ctx.attr._runner[DefaultInfo].files_to_run.executable
    extension = "." + runner.extension if runner.extension else ""
    executable = ctx.actions.declare_file(ctx.label.name + extension)
    ctx.actions.symlink(output = executable, target_file = runner, is_executable = True)
    return executable

def _facts(ctx, environment, variable):
    """Names the facts file of the target in `variable` of `environment`, and answers the runfiles it adds."""
    if not ctx.file.facts:
        return []
    environment[variable] = _rlocation_path(ctx, ctx.file.facts)
    return [ctx.file.facts]

_FACTS_ATTR = attr.label(allow_single_file = [".json"])

def _runner_runfiles(ctx, files):
    return ctx.runfiles(files).merge(ctx.attr._runner[DefaultInfo].default_runfiles)

def _jscpd_test_impl(ctx):
    executable = _runner_executable(ctx)
    config = ctx.file.config
    jscpd = ctx.file._jscpd
    environment = {
        "JSCPD_TEST_JSCPD": _rlocation_path(ctx, jscpd),
        "JSCPD_TEST_CONFIG": _rlocation_path(ctx, config),
        "JSCPD_TEST_CONFIG_PATH": _repository_path(config),
        "JSCPD_TEST_CLASS": ctx.attr.junit_class,
        "JSCPD_TEST_CLONE_CASE": ctx.attr.clone_case,
        "JSCPD_TEST_MARKER_CASE": ctx.attr.marker_case,
        "JSCPD_TEST_TEST_FILE_CASE": ctx.attr.test_file_case,
    }
    if ctx.attr.working_copy:
        environment["JSCPD_TEST_WORKING_COPY"] = "1"
    facts = _facts(ctx, environment, "JSCPD_TEST_FACTS")

    return [
        DefaultInfo(
            executable = executable,
            runfiles = _runner_runfiles(ctx, [executable, jscpd, config] + facts + ctx.files.srcs),
        ),
        RunEnvironmentInfo(environment = environment),
    ]

_jscpd_test = rule(
    implementation = _jscpd_test_impl,
    test = True,
    attrs = {
        "clone_case": attr.string(mandatory = True),
        "config": attr.label(mandatory = True, allow_single_file = [".json"]),
        "facts": _FACTS_ATTR,
        "junit_class": attr.string(mandatory = True),
        "marker_case": attr.string(mandatory = True),
        "srcs": attr.label_list(allow_files = True),
        "test_file_case": attr.string(mandatory = True),
        "working_copy": attr.bool(),
        "_jscpd": attr.label(default = _JSCPD, allow_single_file = True, cfg = "target"),
        "_runner": attr.label(default = _RUNNER, executable = True, cfg = "target"),
    },
)

def _with_working_copy_tags(tags):
    """`tags` with `external` and `no-sandbox`: the test reads the checkout, so Bazel neither sandboxes nor caches it."""
    return tags + [tag for tag in ["external", "no-sandbox"] if tag not in tags]

def jscpd_test(
        name,
        config,
        junit_class,
        srcs = [],
        working_copy = False,
        clone_case = "noCopyPasteClone",
        marker_case = "everyCloneMarkerStatesItsReasonAndEnds",
        test_file_case = "everyRustTestFileHasAtMost1000Lines",
        facts = None,
        tags = [],
        **kwargs):
    """Declares a test that fails when jscpd finds a clone under `config`, a clone marker states no reason, or a Rust
    test file of the scanned files has more than 1000 lines.

    The configuration has no baseline, so each clone fails the test. The test reads the `path`, `format` and `ignore`
    keys of the configuration for its marker check; jscpd reads the whole file.

    A hermetic target (`working_copy = False`) declares every scanned file in `srcs`. jscpd then scans the runfiles
    and follows their links, and Bazel caches the result until a source changes. A Windows host gets no runfiles
    tree, so such a target needs a constraint against Windows.

    A target with `working_copy = True` scans the checkout that holds `config`, like an unsandboxed `jps_test`: it gets
    the tags `external` and `no-sandbox` when `tags` lacks them, Bazel never caches it, and it also sees the files of
    other sessions that a shared checkout holds. Use it only for a system whose sources Bazel does not declare.

    Args:
      name: the name of the test target.
      config: the jscpd configuration file. Its `path` entries are relative to its directory.
      junit_class: the class name of the cases in the JUnit report, such as the name of an older JUnit test.
      srcs: the scanned files of a hermetic target.
      working_copy: scan the checkout instead of the runfiles.
      clone_case: the name of the case that fails on a clone.
      marker_case: the name of the case that checks the clone markers.
      test_file_case: the name of the case that checks the length of the Rust test files.
      facts: the facts file of the system, `code-gates.json`, whose `guide` a clone failure prints.
      tags: the tags of the test.
      **kwargs: the common attributes of a test, such as `size`, `timeout` or `target_compatible_with`.
    """
    _jscpd_test(
        name = name,
        config = config,
        junit_class = junit_class,
        srcs = srcs,
        working_copy = working_copy,
        clone_case = clone_case,
        marker_case = marker_case,
        test_file_case = test_file_case,
        facts = facts,
        tags = _with_working_copy_tags(tags) if working_copy else tags,
        **kwargs
    )

def _accio_test(ctx, prefix, names = {}):
    """The providers of a test that runs accio in the checkout of `anchor`: the variables of the runner start with
    `prefix`, which selects its mode, and `names` adds the report names of the rule, by suffix."""
    executable = _runner_executable(ctx)
    anchor = ctx.file.anchor
    accio = ctx.file._accio
    environment = {
        prefix + "ACCIO": _rlocation_path(ctx, accio),
        prefix + "ANCHOR": _rlocation_path(ctx, anchor),
        prefix + "ANCHOR_PATH": _repository_path(anchor),
    }
    for suffix, value in names.items():
        environment[prefix + suffix] = value
    facts = _facts(ctx, environment, prefix + "FACTS")
    return [
        DefaultInfo(executable = executable, runfiles = _runner_runfiles(ctx, [executable, accio, anchor] + facts)),
        RunEnvironmentInfo(environment = environment, inherited_environment = _ACCIO_INHERITED_ENVIRONMENT),
    ]

_ACCIO_TEST_ATTRS = {
    "anchor": attr.label(mandatory = True, allow_single_file = True),
    "facts": _FACTS_ATTR,
    "_accio": attr.label(default = _ACCIO, allow_single_file = True, cfg = "target"),
    "_runner": attr.label(default = _RUNNER, executable = True, cfg = "target"),
}

def _accio_unused_test_impl(ctx):
    return _accio_test(ctx, "ACCIO_UNUSED_TEST_", {"CASE": ctx.attr.case, "CLASS": ctx.attr.junit_class})

_accio_unused_test = rule(
    implementation = _accio_unused_test_impl,
    test = True,
    attrs = _ACCIO_TEST_ATTRS | {
        "case": attr.string(mandatory = True),
        "junit_class": attr.string(mandatory = True),
    },
)

def _accio_check_test_impl(ctx):
    return _accio_test(ctx, "ACCIO_CHECK_TEST_")

# The runner names the report of the check in the form of a Rust test, so the rule takes no report names.
_accio_check_test = rule(
    implementation = _accio_check_test_impl,
    test = True,
    attrs = _ACCIO_TEST_ATTRS,
)

def accio_unused_test(
        name,
        anchor,
        junit_class,
        case = "noUnusedDeclaration",
        facts = None,
        tags = [],
        **kwargs):
    """Declares a test that fails when `accio unused` lists a declaration of the scope of `facts`, off unless the flag
    is on.

    The test reads the checkout that holds `anchor`, with the index home of the user, so it gets the tags `external`
    and `no-sandbox`. A declaration that stays without a use carries the mark of its language that `accio unused --help`
    names, and accio leaves it out. Each listed declaration is a failed case named `<path> <kind> <parent>.<name>`,
    without its line, so a CI history and a mute stay with it. The target is incompatible unless
    `//tools/jscpd-test:unused` is on, so `bazel test //...` skips it.

    Args:
      name: the name of the test target.
      anchor: a file of the package, such as its jscpd configuration; the test finds the checkout through it.
      junit_class: the class name of the cases in the JUnit report.
      case: the name of the case that fails when accio gives no complete answer.
      facts: the facts file of the system, `code-gates.json`: its `unusedScopes` are the `--scope` entries, relative to
        the directory of `anchor` or patterns of accio, its `unusedLanguages` the `--lang` entries, and its
        `unusedGuide` a failure prints. Without it the scope is the directory of `anchor`, with every language.
      tags: the tags of the test.
      **kwargs: the common attributes of a test, such as `size` or `timeout`.
    """
    _accio_unused_test(
        name = name,
        anchor = anchor,
        junit_class = junit_class,
        case = case,
        facts = facts,
        tags = _with_working_copy_tags(tags),
        target_compatible_with = select({
            _UNUSED_ON: [],
            "//conditions:default": ["@platforms//:incompatible"],
        }),
        **kwargs
    )

def accio_check_test(
        name,
        anchor,
        facts = None,
        tags = [],
        **kwargs):
    """Declares a test that fails on each violation that `accio check` finds under the directory of `anchor`, with the
    rules file of the repository, `.accio/rules.toml`.

    The test reads the checkout that holds `anchor` and an accio index outside the sandbox, so it gets the tags
    `external` and `no-sandbox`. The JUnit report has the form of a Rust test: the suite is the label of the target,
    and every case has the class `code_rules`. Each file and rule with violations is a failed case named
    `<path> <rule>`, and each file with marker faults is a failed case named `<path> marker-fault`. A name holds no
    line, so a CI history and a mute stay with it. The case `answer_is_complete` fails when accio gives no complete
    answer, or an answer from an index without full coverage. A site that accio did not decide fails no case.

    The test reads the index home of the user by default. With `ACCIO_GATE_INDEX=prebuilt` in the test environment, it
    reads the index that `code-gates.cmd <system> --index` built in the same `ACCIO_HOME`, and it builds no index.

    The test also gets the tag `manual`, so `bazel test //...` and a broad run of `bt` skip it. A broad run has no
    prebuilt index, and the test would build an index in the index home of the user. Run it by its label, or with
    `code-gates.cmd <system> --check`.

    Args:
      name: the name of the test target.
      anchor: a file of the directory of the system, such as its jscpd configuration; the test finds the checkout
        through it, and checks the files under its directory.
      facts: the facts file of the system, `code-gates.json`: its `checkGuide` a failure prints. Its `index.closure`
        names the prebuilt index, and its `checkLanguages` and `unusedLanguages` give the gate of that index.
      tags: the tags of the test.
      **kwargs: the common attributes of a test, such as `size` or `timeout`.
    """
    _accio_check_test(
        name = name,
        anchor = anchor,
        facts = facts,
        tags = _with_working_copy_tags(tags) + ([] if "manual" in tags else ["manual"]),
        **kwargs
    )

def code_gates(
        name,
        jscpd_config,
        junit_class,
        unused_junit_class,
        code_rules = False,
        facts = None,
        srcs = [],
        working_copy = False,
        duplicate_code_name = None,
        clone_case = "noCopyPasteClone",
        marker_case = "everyCloneMarkerStatesItsReasonAndEnds",
        unused_case = "noUnusedDeclaration",
        size = None,
        target_compatible_with = None,
        tags = [],
        duplicate_code_tags = [],
        **kwargs):
    """Declares the code gates of a system: `<name>-duplicate-code_test`, `<name>-unused-code_test`, and
    `<name>-code-rules_test` when `code_rules` is true.

    The first is a `jscpd_test` with `jscpd_config`, `srcs` and `working_copy`. The second is an `accio_unused_test`
    with `jscpd_config` as its anchor; it reads the checkout whatever `working_copy` says, and it is off until the flag
    `//tools/jscpd-test:unused` is on. The third is an `accio_check_test` with the same anchor; it also reads the
    checkout, and it is `manual`. All read `facts`, which `code-gates.cmd` reads too.

    Args:
      name: the name of the system, the prefix of both targets.
      jscpd_config: the jscpd configuration file of the system.
      junit_class: the class name of the cases of the copy-paste test in the JUnit report.
      unused_junit_class: the class name of the cases of the unused test in the JUnit report.
      code_rules: declare the accio check of the rules of `.accio/rules.toml`. Its report has the form of a Rust test,
        so it takes no class name.
      facts: the facts file of the system, `code-gates.json` beside `jscpd_config`: the guide sentences, the scope
        entries of the unused test, and the closure and the gate of the CI index.
      srcs: the scanned files of a hermetic copy-paste test.
      working_copy: the copy-paste test scans the checkout instead of the runfiles.
      duplicate_code_name: the name of the copy-paste test instead of `<name>-duplicate-code_test`, so an older
        target keeps its name and its history.
      clone_case: the name of the clone case of the copy-paste test.
      marker_case: the name of the marker case of the copy-paste test.
      unused_case: the name of the case of the unused test that fails when accio gives no complete answer.
      size: the size of the copy-paste test.
      target_compatible_with: the constraints of the copy-paste test, such as one against Windows for a hermetic one.
      tags: the tags of all tests.
      duplicate_code_tags: the tags of the copy-paste test only, such as `manual` when a CI step runs it by its label.
      **kwargs: the other common attributes of all tests.
    """
    jscpd_test(
        name = duplicate_code_name or name + "-duplicate-code_test",
        config = jscpd_config,
        junit_class = junit_class,
        srcs = srcs,
        working_copy = working_copy,
        clone_case = clone_case,
        marker_case = marker_case,
        facts = facts,
        size = size,
        target_compatible_with = target_compatible_with,
        tags = tags + duplicate_code_tags,
        **kwargs
    )
    accio_unused_test(
        name = name + "-unused-code_test",
        anchor = jscpd_config,
        junit_class = unused_junit_class,
        case = unused_case,
        facts = facts,
        timeout = "long",
        tags = tags,
        **kwargs
    )
    if code_rules:
        accio_check_test(
            name = name + "-code-rules_test",
            anchor = jscpd_config,
            facts = facts,
            timeout = "long",
            tags = tags,
            **kwargs
        )
