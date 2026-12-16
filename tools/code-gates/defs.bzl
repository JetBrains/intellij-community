"""The code gates of a system of the repository: `code_gates`, and the three tests that it declares.

- `accio_duplicates_test` fails on a copy-paste clone. It runs the binary of this package, which runs
  `accio duplicates --match exact` through `community/tools/accio.cmd` of the checkout over the scope of the facts file,
  and the binary writes a JUnit report with three cases of the class `copy_paste`. The second case fails on a clone
  marker without a reason, and the third case fails on a Rust test file of more than 1500 lines.
- `accio_unused_test` fails on a declaration that nothing uses. It runs the same binary, which runs `accio unused`,
  and writes a JUnit report of the class `unused_code`: the case `answer_is_complete` fails when accio gives no
  complete answer, and each declaration that accio lists is a failed case. The flag `//tools/code-gates:unused` turns
  it on; it is off by default.
- `accio_check_test` fails on each violation of the rules file of the system, `code-rules.toml` in its directory. It
  runs the same binary, which runs `accio check --rules` over the directory of the system. It writes a JUnit report of the class
  `code_rules`: the case `answer_is_complete` fails when accio gives no complete answer on a full index, and each file
  and rule with violations is a failed case. It has the tag `manual`, so only its label or `code-gates.cmd` runs it.

Each report has the form of a Rust test: the suite is the label of the target, and the class and the case names are
fixed by the binary. A rule takes no class or case name.

All read the facts file of the system, `code-gates.json` (`src/facts.rs`), which also marks the directory of the
system: the guide sentences, the scopes and the languages of the copy-paste and the unused tests, and the closure and
the gate of the CI index. `community/tools/code-gates.cmd` runs the same binary on the command line with the same file,
and with no Bazel.

An accio test reads the index home of the user by default. Without an index of the whole checkout there, the copy-paste
test builds and reads an index of its scope alone. On CI, `code-gates.cmd <system> --index` first builds one index in
the `ACCIO_HOME` of the build, and the Bazel step passes `--test_env=ACCIO_HOME=<home>` and
`--test_env=ACCIO_GATE_INDEX=prebuilt`. The step also passes the `CARGO_HOME` and the `RUST_SRC_PATH` of the index
build, because accio opens an index with the library environment of its process. The test then reads that index and
builds none. The runner itself sets `ACCIO_CLOSURE`, `ACCIO_GATE` and `ACCIO_TRUST_CHECKOUT` for each accio command of
that index, so the step passes none of them. The module documentation of `src/main.rs`, `src/unused.rs`, `src/check.rs`,
`src/accio.rs`, `src/index.rs` and `src/cli.rs` describes the runs.
"""

# A `Label` resolves each target in the community module, so a caller of another module gets the same files.
_RUNNER = Label("//tools/code-gates:runner")
_ACCIO = Label("//tools:accio.cmd")
_UNUSED_ON = Label("//tools/code-gates:unused_on")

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

def _with_working_copy_tags(tags):
    """`tags` with `external` and `no-sandbox`: the test reads the checkout, so Bazel neither sandboxes nor caches it."""
    return tags + [tag for tag in ["external", "no-sandbox"] if tag not in tags]

def _accio_test(ctx, prefix):
    """The providers of a test that runs accio in the checkout of `anchor`: the variables of the runner start with
    `prefix`, which selects its mode."""
    executable = _runner_executable(ctx)
    anchor = ctx.file.anchor
    accio = ctx.file._accio
    environment = {
        prefix + "ACCIO": _rlocation_path(ctx, accio),
        prefix + "ANCHOR": _rlocation_path(ctx, anchor),
        prefix + "ANCHOR_PATH": _repository_path(anchor),
    }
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
    return _accio_test(ctx, "ACCIO_UNUSED_TEST_")

_accio_unused_test = rule(
    implementation = _accio_unused_test_impl,
    test = True,
    attrs = _ACCIO_TEST_ATTRS,
)

def _accio_duplicates_test_impl(ctx):
    return _accio_test(ctx, "ACCIO_DUPLICATES_TEST_")

_accio_duplicates_test = rule(
    implementation = _accio_duplicates_test_impl,
    test = True,
    attrs = _ACCIO_TEST_ATTRS,
)

def _accio_check_test_impl(ctx):
    return _accio_test(ctx, "ACCIO_CHECK_TEST_")

_accio_check_test = rule(
    implementation = _accio_check_test_impl,
    test = True,
    attrs = _ACCIO_TEST_ATTRS,
)

def accio_duplicates_test(
        name,
        anchor,
        tags = [],
        **kwargs):
    """Declares a test that fails when `accio duplicates --match exact` lists a clone in the scope of `anchor`, a clone
    marker states no reason, or a Rust test file of the scope has more than 1500 lines.

    The test reads the checkout that holds `anchor` and an accio index outside the sandbox, so it gets the tags
    `external` and `no-sandbox`, and Bazel never caches it. It also sees the files of other sessions that a shared
    checkout holds. There is no baseline, so each clone fails the test. On the index home of the user without an index
    of the whole checkout, the test builds and reads an index of its scope alone.

    Args:
      name: the name of the test target.
      anchor: the facts file of the system, `code-gates.json`: its `duplicateScopes` are the `--scope` entries,
        relative to its directory or patterns of accio, its `duplicateLanguages` the languages, and its `guide` a
        failure prints. The test finds the checkout through it.
      tags: the tags of the test.
      **kwargs: the common attributes of a test, such as `size`, `timeout` or `target_compatible_with`.
    """
    _accio_duplicates_test(
        name = name,
        anchor = anchor,
        facts = anchor,
        tags = _with_working_copy_tags(tags),
        **kwargs
    )

def accio_unused_test(
        name,
        anchor,
        facts = None,
        tags = [],
        **kwargs):
    """Declares a test that fails when `accio unused` lists a declaration of the scope of `facts`, off unless the flag
    is on.

    The test reads the checkout that holds `anchor`, with the index home of the user, so it gets the tags `external`
    and `no-sandbox`. A declaration that stays without a use carries the mark of its language that `accio unused --help`
    names, and accio leaves it out. Each listed declaration is a failed case named `<path> <kind> <parent>.<name>`,
    without its line, so a CI history and a mute stay with it. The target is incompatible unless
    `//tools/code-gates:unused` is on, so `bazel test //...` skips it.

    Args:
      name: the name of the test target.
      anchor: a file of the package, such as its facts file; the test finds the checkout through it.
      facts: the facts file of the system, `code-gates.json`: its `unusedScopes` are the `--scope` entries, relative to
        the directory of `anchor` or patterns of accio, its `unusedLanguages` the `--lang` entries, and its
        `unusedGuide` a failure prints. Without it the scope is the directory of `anchor`, with every language.
      tags: the tags of the test.
      **kwargs: the common attributes of a test, such as `size` or `timeout`.
    """
    _accio_unused_test(
        name = name,
        anchor = anchor,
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
    rules file of the system, `code-rules.toml` in the directory of `anchor`. A system without the file fails the case
    `answer_is_complete`.

    The test reads the checkout that holds `anchor` and an accio index outside the sandbox, so it gets the tags
    `external` and `no-sandbox`. The JUnit report has the form of a Rust test: the suite is the label of the target,
    and every case has the class `code_rules`. Each file and rule with violations is a failed case named
    `<path> <rule>`, and each file with marker faults is a failed case named `<path> marker-fault`. Each rule that
    reads no file of the tree is a failed case named `<rule> rule-fault`. A name holds no line, so a CI history and a
    mute stay with it. The case `answer_is_complete` fails when accio gives no complete
    answer, or an answer from an index without full coverage. A site that accio did not decide fails no case.

    The test reads the index home of the user by default. With `ACCIO_GATE_INDEX=prebuilt` in the test environment, it
    reads the index that `code-gates.cmd <system> --index` built in the same `ACCIO_HOME`, and it builds no index.

    The test also gets the tag `manual`, so `bazel test //...` and a broad run of `bt` skip it. A broad run has no
    prebuilt index, and the test would build an index in the index home of the user. Run it by its label, or with
    `code-gates.cmd <system> --check`.

    Args:
      name: the name of the test target.
      anchor: a file of the directory of the system, such as its facts file; the test finds the checkout through it,
        and checks the files under its directory.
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
        facts,
        code_rules = False,
        duplicate_code_name = None,
        target_compatible_with = None,
        tags = [],
        duplicate_code_tags = [],
        **kwargs):
    """Declares the code gates of a system: `<name>-duplicate-code_test`, `<name>-unused-code_test`, and
    `<name>-code-rules_test` when `code_rules` is true.

    The first is an `accio_duplicates_test`. The second is an `accio_unused_test`, off until the flag
    `//tools/code-gates:unused` is on. The third is an `accio_check_test`, and it is `manual`. All read the checkout,
    and all take `facts` as their anchor, which `code-gates.cmd` reads too.

    Args:
      name: the name of the system, the prefix of the targets.
      facts: the facts file of the system, `code-gates.json` in its directory: the guide sentences, the scopes and the
        languages of the copy-paste and the unused tests, and the closure and the gate of the CI index.
      code_rules: declare the accio check of the rules of `code-rules.toml` in the directory of the system.
      duplicate_code_name: the name of the copy-paste test instead of `<name>-duplicate-code_test`, so an older
        target keeps its name and its history.
      target_compatible_with: the constraints of the copy-paste test.
      tags: the tags of all tests.
      duplicate_code_tags: the tags of the copy-paste test only, such as `manual` when a CI step runs it by its label.
      **kwargs: the other common attributes of all tests.
    """
    accio_duplicates_test(
        name = duplicate_code_name or name + "-duplicate-code_test",
        anchor = facts,
        target_compatible_with = target_compatible_with,
        tags = tags + duplicate_code_tags,
        **kwargs
    )
    accio_unused_test(
        name = name + "-unused-code_test",
        anchor = facts,
        facts = facts,
        timeout = "long",
        tags = tags,
        **kwargs
    )
    if code_rules:
        accio_check_test(
            name = name + "-code-rules_test",
            anchor = facts,
            facts = facts,
            timeout = "long",
            tags = tags,
            **kwargs
        )
