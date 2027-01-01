"""The files of one or more archives as one directory, with the inventory that a component reads."""

load(":dist_tool_info.bzl", "dist_tool_inputs")

DistExtractedTreeInfo = provider(
    doc = "A directory that `archive-tree` extracted.",
    fields = {
        "tree": "The directory.",
        "metadata": "The inventory of the directory: the hash and the mode of each file, so a component hashes no file again.",
    },
)

def _dist_extracted_tree_impl(ctx):
    tree = ctx.actions.declare_directory(ctx.label.name + "/tree")
    metadata = ctx.actions.declare_file(ctx.label.name + ".metadata.json")
    spec = ctx.actions.declare_file(ctx.label.name + ".spec.json")
    content = {
        "files": [
            {"destination": destination, "source": target[DefaultInfo].files.to_list()[0].path}
            for target, destination in ctx.attr.files.items()
        ],
        "items": [
            {
                "archive": archive.path,
                "copyLinks": ctx.attr.copy_links,
                "executables": ctx.attr.executables,
                "includes": ctx.attr.includes,
                "shortenLinks": True,
                "stripComponents": ctx.attr.strip_components,
            }
            for archive in ctx.files.archives
        ],
    }
    if ctx.files.deps_json_backend:
        content["depsJson"] = {
            "backendArchives": [archive.path for archive in ctx.files.deps_json_backend],
            "backendPath": ctx.attr.deps_json_backend_path,
        }
    ctx.actions.write(spec, json.encode(content) + "\n")
    args = ctx.actions.args()
    args.add(spec, format = "--spec=%s")
    args.add_all([tree], format_each = "--output-dir=%s", expand_directories = False)
    args.add(metadata, format = "--metadata-file=%s")
    ctx.actions.run(
        arguments = [args],
        executable = ctx.executable._archive_tree,
        inputs = [spec] + ctx.files.archives + ctx.files.files + ctx.files.deps_json_backend,
        mnemonic = "ExtractArchiveTree",
        outputs = [tree, metadata],
        progress_message = "Extracting %d archives of %%{label}" % len(ctx.files.archives),
        tools = dist_tool_inputs(ctx.attr._archive_tree),
    )
    return [
        DefaultInfo(files = depset([tree])),
        DistExtractedTreeInfo(metadata = metadata, tree = tree),
    ]

dist_extracted_tree = rule(
    doc = """Extracts archives into one directory. When two archives hold one path, the first archive gives the file.

    A file gets the executable bit when its archive gives it one or when a pattern of `executables` matches it. A link that goes through
    another link, as in a framework of macOS, points to the place that it resolves to.
    """,
    implementation = _dist_extracted_tree_impl,
    attrs = {
        "archives": attr.label_list(allow_files = True, mandatory = True),
        "includes": attr.string_list(doc = "The rules that select the entries. A rule with a leading `!` excludes. No rule selects each entry."),
        "executables": attr.string_list(doc = "The patterns of the paths that get the executable bit."),
        "copy_links": attr.bool(doc = "Whether each link becomes a copy of its target. An installer of Windows holds no links."),
        "strip_components": attr.int(doc = "The number of leading path elements that each entry loses before `includes` applies."),
        "files": attr.label_keyed_string_dict(
            allow_files = True,
            doc = "Maps a file to its path in the tree. No archive may give the same path.",
        ),
        "deps_json_backend": attr.label_list(
            allow_files = True,
            doc = """The archives of the .NET backend that a tool uses. Each library of these archives in a `.deps.json` file at the root of the
            tree gets the prefix `deps_json_backend_path`. The action fails when neither the backend nor the tree holds a library.""",
        ),
        "deps_json_backend_path": attr.string(doc = "The path from the tree to the backend in a distribution."),
        "_archive_tree": attr.label(default = "//platform/build-scripts/bazel-rules:archive_tree", executable = True, cfg = "exec"),
    },
)
