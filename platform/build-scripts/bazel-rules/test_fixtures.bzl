"""The file fixtures of the analysis tests of the distribution rules.

A fixture starts no shell, because the Windows build agents have no bash: it writes a file with `ctx.actions.write`, or it
extracts an empty archive with the zipper.
"""

# The bytes of an empty zip archive: one end of central directory record.
EMPTY_JAR = "PK\005\006" + ("\000" * 18)

# The zipper attribute of a rule that calls `empty_tree`.
ZIPPER = attr.label(default = "@bazel_tools//tools/zip:zipper", executable = True, cfg = "exec")

def _fixture_file_impl(ctx):
    ctx.actions.write(ctx.outputs.out, ctx.attr.content)
    return [DefaultInfo(files = depset([ctx.outputs.out]))]

fixture_file = rule(
    doc = "A file at the declared path `out` with the text `content`.",
    implementation = _fixture_file_impl,
    attrs = {
        "content": attr.string(),
        "out": attr.output(mandatory = True),
    },
)

def empty_tree(ctx, tree, mnemonic):
    """Materializes the declared directory `tree` as an empty tree artifact.

    The rule of `ctx` has the attribute `_zipper = ZIPPER`.

    Args:
        ctx: The context of the rule.
        tree: The declared directory.
        mnemonic: The mnemonic of the action.
    """
    archive = ctx.actions.declare_file(tree.basename + ".empty.zip", sibling = tree)
    ctx.actions.write(archive, EMPTY_JAR)
    ctx.actions.run(
        executable = ctx.executable._zipper,
        arguments = ["x", archive.path, "-d", tree.path],
        inputs = [archive],
        outputs = [tree],
        mnemonic = mnemonic,
    )
