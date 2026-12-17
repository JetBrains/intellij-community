"""The Bazel code gate of a system of the repository: `code_gates`, and the `accio_unused_test` that it declares.

`accio_unused_test` fails on a declaration that nothing uses. It runs the binary of this package, which runs
`accio unused` through `community/tools/accio.cmd` of the checkout, and writes a JUnit report of the class
`unused_code`: the case `answer_is_complete` fails when accio gives no complete answer, and each declaration that accio
lists is a failed case. The report has the form of a Rust test: the suite is the label of the target. The flag
`//tools/code-gates:unused` turns it on; it is off by default.

The test reads the facts file of the system, `code-gates.json` (`src/facts.rs`), which also marks the directory of the
system. `community/tools/code-gates.cmd` runs the same binary on the command line with the same file, and with no
Bazel. The copy-paste check and the accio check of a system have no Bazel target: the command line runs accio, and
accio reports the TeamCity tests of each, see `src/cli.rs`.

The test reads the index home of the user by default. With `ACCIO_GATE_INDEX=prebuilt` in the test environment, it
reads the index that `code-gates.cmd <system> --index` built in the same `ACCIO_HOME`, see `src/accio.rs` and
`src/index.rs`.
"""

# A `Label` resolves each target in the community module, so a caller of another module gets the same files.
_RUNNER = Label("//tools/code-gates:runner")
_ACCIO = Label("//tools:accio.cmd")
_UNUSED_ON = Label("//tools/code-gates:unused_on")

# The variables that an accio test takes from the environment of the client: the index home of accio and the cache of
# the wrapper live under the home of the user, and the wrapper looks for a newer accio on the PATH. `ACCIO_GATE_INDEX`
# selects the prebuilt index of CI. accio opens an index with the library environment of its process, so a query sees
# the `ACCIO_BAZEL_OUTPUT_BASE`, `CARGO_HOME`, and `RUST_SRC_PATH` that built the index.
_ACCIO_INHERITED_ENVIRONMENT = [
    "ACCIO_BAZEL_OUTPUT_BASE",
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

def code_gates(
        name,
        facts,
        tags = [],
        **kwargs):
    """Declares the Bazel code gate of a system: `<name>-unused-code_test`, an `accio_unused_test`.

    The test is off until the flag `//tools/code-gates:unused` is on. It reads the checkout, and it takes `facts` as its
    anchor, which `code-gates.cmd` reads too. The copy-paste check and the accio check of a system have no Bazel
    target: a CI step runs `code-gates.cmd <system>` and `code-gates.cmd <system> --check`, and accio reports their
    TeamCity tests.

    Args:
      name: the name of the system, the prefix of the target.
      facts: the facts file of the system, `code-gates.json` in its directory: the guide sentences, the scopes and the
        languages of the gates, and the closure and the gate of the CI index.
      tags: the tags of the test.
      **kwargs: the other common attributes of the test.
    """
    accio_unused_test(
        name = name + "-unused-code_test",
        anchor = facts,
        facts = facts,
        timeout = "long",
        tags = tags,
        **kwargs
    )
