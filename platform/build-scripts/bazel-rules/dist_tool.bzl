"""A tool binary of the distribution build that every product shares."""

load("//build/rust-tools:defs.bzl", "RUST_TOOLCHAIN_TYPE", "RUST_TOOL_IDENTITY_ATTRS", "rust_tool_identity_inputs")
load(":dist_tool_info.bzl", "DistToolInfo")

_STAMP_CLASS_FLAG = str(Label("//build:dist_stamp_class"))
_LTO = str(Label("@rules_rust//rust/settings:lto"))
_EXEC_LTO = str(Label("//build/rust-tools:exec_lto"))

def _dist_tool_transition_impl(_settings, _attr):
    return {
        _STAMP_CLASS_FLAG: "",
        _LTO: "manual",
        _EXEC_LTO: "thin",
    }

# Resets the product stamp class so every product shares one tool binary, and enables Thin LTO for the tool.
_dist_tool_transition = transition(
    implementation = _dist_tool_transition_impl,
    inputs = [],
    outputs = [_STAMP_CLASS_FLAG, _LTO, _EXEC_LTO],
)

def _dist_tool_impl(ctx):
    tool = ctx.executable.tool

    # Under a directory of the target's name, so the executable keeps the tool's own basename.
    executable = ctx.actions.declare_file(ctx.label.name + "/" + tool.basename)
    ctx.actions.symlink(output = executable, target_file = tool, is_executable = True)

    # The identity has one path on every host, so its name drops the `.exe` of a Windows binary.
    name = tool.basename.removesuffix(".exe")
    inputs = rust_tool_identity_inputs(ctx, ctx.attr.tool)
    files = inputs.files + ctx.files._manifests
    lock = ctx.file._lock
    entries = ctx.actions.args()
    entries.set_param_file_format("multiline")
    entries.add_all(inputs.facts, format_each = "fact=%s")
    entries.add_all(files, map_each = _identity_file_entry)

    # Only the packages of the crates that the tool links enter the identity, so a lock line of another crate leaves it.
    entries.add_all(inputs.locked, format_each = "locked=%s")
    entries.add("lock=%s=%s" % (lock.short_path, lock.path))
    flag_file = ctx.actions.declare_file(ctx.label.name + "/" + name + ".identity-entries")
    ctx.actions.write(flag_file, entries)

    identity = ctx.actions.declare_file(ctx.label.name + "/" + name + ".identity")
    ctx.actions.run(
        executable = ctx.executable._identity_writer,
        arguments = ["--flagfile=" + flag_file.path, "--output=" + identity.path],
        inputs = files + [lock, flag_file],
        outputs = [identity],
        mnemonic = "DistToolIdentity",
        progress_message = "Writing the identity of %s" % tool.basename,
    )
    return [
        DefaultInfo(executable = executable, files = depset([executable])),
        DistToolInfo(identity = identity),
    ]

def _identity_file_entry(file):
    return "file=%s=%s" % (file.short_path, file.path)

dist_tool = rule(
    doc = """One tool binary for all products, with its identity.

A rule reached in a product configuration names its tool with `cfg = "exec"`. The exec configuration keeps the product
flag, so each product compiled its own copy of the tool, and a worker tool started one process per product. This rule
resets the flag and enables Thin LTO, so every product gets the same optimized binary.

`DistToolInfo` holds `<name>/<tool>.identity`, and every action of the tool declares it as an input with
`dist_tool_inputs`. The file states the crates, the sources, the Rust toolchain and the rules_rs sources of the tool,
and it is equal on every host. The remote cache key of an action of the tool omits the binary and its runfiles and keeps
this file, see `community/build/bazel_scrubbing.cfg`.""",
    implementation = _dist_tool_impl,
    cfg = _dist_tool_transition,
    executable = True,
    toolchains = [RUST_TOOLCHAIN_TYPE],
    attrs = dict(
        RUST_TOOL_IDENTITY_ATTRS,
        tool = attr.label(mandatory = True, executable = True, cfg = "target", doc = "The tool binary."),
        _allowlist_function_transition = attr.label(default = Label("@bazel_tools//tools/allowlists/function_transition_allowlist")),
        _identity_writer = attr.label(
            default = "//build/dist-tools/bins/tool-identity",
            executable = True,
            cfg = "exec",
        ),
        _manifests = attr.label(default = "//build/dist-tools:tool_identity_manifests"),
        _lock = attr.label(default = "//build/dist-tools:Cargo.lock", allow_single_file = True),
    ),
)
