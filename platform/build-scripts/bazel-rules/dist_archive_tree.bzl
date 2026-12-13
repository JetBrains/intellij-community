"""The files of one unpacked archive that a component places below one directory, as an `archive-tree` asset selects them.

The packer extracts an `archive-tree` asset of a plugin out of the archive file. A home file of a product comes from an
`extracted_download_repo` instead, and `intellij_packed_jars_component` places it (`archive_trees`). This rule selects
the files of such an asset at analysis, with the same rules: the includes select the files, and a file gets the
executable bit when its archive gives it one or when an executable pattern matches it. A link gets no executable bit.
"""

load(":java_glob.bzl", "java_glob", "java_glob_matches", "java_globs_match")

DistArchiveTreeInfo = provider(
    doc = "The files of one unpacked archive that an `archive-tree` asset selects, with their executable bits.",
    fields = {
        "files": "The selected `File`s. The label name of a file is its path in the archive.",
        "executables": "The archive paths of the selected files that get the executable bit.",
        "executable_list": "The executable list of the archive, or None. The collector reads its links and checks the modes against it.",
    },
)

def _include_rules(includes, what):
    """The includes as `struct(exclude, glob)` rules. A rule with a leading `!` excludes the files that it matches."""
    rules = []
    for include in includes:
        exclude = include.startswith("!")
        pattern = include[1:] if exclude else include
        if not pattern:
            fail("%s: an include needs a pattern, not '%s'" % (what, include))
        rules.append(struct(exclude = exclude, glob = java_glob(pattern, what)))
    return rules

def _included(rules, path):
    """`Dependency.FilePatternRules` of the CIDR build: the last rule that matches decides.

    With no rule that includes, a path that no rule matches is included. With such a rule, the path is excluded.
    """
    result = all([rule.exclude for rule in rules])
    for rule in rules:
        if java_glob_matches(rule.glob, path):
            result = not rule.exclude
    return result

def _dist_archive_tree_impl(ctx):
    modes = [ctx.attr.executable_files, ctx.attr.link_files, ctx.attr.executable_list]
    if any(modes) and not all(modes):
        fail("%s: executable_files, link_files and executable_list go together" % ctx.label)
    rules = _include_rules(ctx.attr.includes, "%s includes" % ctx.label)
    globs = [java_glob(pattern, "%s executables" % ctx.label) for pattern in ctx.attr.executables]
    archive_executables = {file.path: True for file in ctx.files.executable_files}
    links = {file.path: True for file in ctx.files.link_files}
    selected = []
    executables = []
    for file in ctx.files.files:
        if file.is_directory:
            fail("%s: %s provides the directory %s; an unpacked archive provides ordinary files" % (ctx.label, ctx.attr.files.label, file.path))
        path = file.owner.name
        if not _included(rules, path):
            continue
        selected.append(file)
        if file.path in links:
            continue
        if file.path in archive_executables or java_globs_match(globs, path):
            executables.append(path)
    if not selected and not ctx.attr.allow_empty:
        fail("%s: the includes select no file of %s" % (ctx.label, ctx.attr.files.label))
    return [
        DefaultInfo(files = depset(selected)),
        DistArchiveTreeInfo(files = selected, executables = executables, executable_list = ctx.file.executable_list),
    ]

dist_archive_tree = rule(
    doc = """Selects the files of one unpacked archive for an `archive-tree` asset of a home.

    Without an executable list, as for a Windows target, a file gets the executable bit only by a pattern.
    """,
    implementation = _dist_archive_tree_impl,
    attrs = {
        "files": attr.label(
            mandatory = True,
            allow_files = True,
            doc = "The `files` filegroup of an `extracted_download_repo`.",
        ),
        "executable_files": attr.label(
            allow_files = True,
            doc = "The `executable_files` filegroup of the same repository: the files that the archive makes executable.",
        ),
        "link_files": attr.label(
            allow_files = True,
            doc = "The `link_files` filegroup of the same repository: the links of the archive.",
        ),
        "executable_list": attr.label(
            allow_single_file = True,
            doc = "The `executables.json` of the same repository.",
        ),
        "allow_empty": attr.bool(
            doc = "Whether the includes may select no file, as for a product archive tree of a product that the archive has no file for.",
        ),
        "includes": attr.string_list(
            doc = "The rules that select the files, in their order. A rule with a leading `!` excludes. No rule selects every file.",
        ),
        "executables": attr.string_list(
            doc = "The patterns of the archive paths that get the executable bit, beside the files that the archive makes executable.",
        ),
    },
)
