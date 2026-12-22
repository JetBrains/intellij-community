load("//:jvm.bzl", "ResourceGroupInfo", "jvm_library")

visibility("private")

def _resource_group_impl(ctx):
    directory = ctx.actions.declare_directory(ctx.label.name + "_directory")
    outputs = [directory]
    default_output = directory
    if ctx.attr.gives_jar:
        default_output = ctx.actions.declare_file(ctx.label.name + ".jar")
        outputs.append(default_output)

    # An analysis test runs no action.
    ctx.actions.run(executable = "false", outputs = outputs)
    return [
        ResourceGroupInfo(files = [directory], strip_prefix = directory.path, add_prefix = ""),
        DefaultInfo(files = depset([default_output])),
    ]

_resource_group = rule(
    doc = "A resource group over a directory. Its default output is that directory, or a jar with `gives_jar`.",
    implementation = _resource_group_impl,
    attrs = {
        "gives_jar": attr.bool(),
    },
)

_LibraryInfo = provider(fields = ["resource_jars"])

def _library_aspect_impl(_target, ctx):
    return [_LibraryInfo(resource_jars = ctx.rule.files.resource_jars)]

_library_aspect = aspect(implementation = _library_aspect_impl)

_ActionsInfo = provider(fields = ["actions"])

def _actions_aspect_impl(target, _ctx):
    return [_ActionsInfo(actions = target.actions)]

_actions_aspect = aspect(implementation = _actions_aspect_impl)

def _resource_group_jars_test_impl(ctx):
    jars = [jar for target in ctx.attr.jars for jar in target[DefaultInfo].files.to_list()]
    failures = []

    jar_names = [jar.basename for jar in jars]
    if jar_names != ctx.attr.expected_jars:
        failures.append("The targets give %s, expected %s" % (jar_names, ctx.attr.expected_jars))

    # The library is on the jvm platform, so its resource jars and `jars` are files of two configurations.
    # The paths below the output root are equal.
    if [jar.short_path for jar in ctx.attr.library[_LibraryInfo].resource_jars] != [jar.short_path for jar in jars]:
        failures.append("The library must take the jars of the targets as its resource jars")

    # A reader of the library finds each resource group in the `ResourceGroupInfo` of its target.
    group_directories = [
        target[ResourceGroupInfo].files[0].basename if ResourceGroupInfo in target else ""
        for target in ctx.attr.jars
    ]
    if group_directories != ctx.attr.expected_group_directories:
        failures.append("The targets return the resource groups %s, expected %s" % (group_directories, ctx.attr.expected_group_directories))

    packed = [
        (
            action.mnemonic,
            [file.basename for file in action.inputs.to_list() if file.is_directory],
            [file.basename for file in action.outputs.to_list()],
        )
        for target in ctx.attr.jars
        for action in target[_ActionsInfo].actions
    ]
    expected_packed = [("JvmResourceJar", [ctx.attr.packed_directory], [ctx.attr.packed_jar])]
    if packed != expected_packed:
        failures.append("The target packs %s, expected %s" % (packed, expected_packed))

    return [AnalysisTestResultInfo(
        success = not failures,
        message = "\n".join(failures) if failures else "The library takes each resource group as jars",
    )]

_resource_group_jars_test = rule(
    implementation = _resource_group_jars_test_impl,
    analysis_test = True,
    attrs = {
        "library": attr.label(aspects = [_library_aspect]),
        "jars": attr.label_list(aspects = [_actions_aspect]),
        "expected_jars": attr.string_list(),
        "expected_group_directories": attr.string_list(),
        "packed_directory": attr.string(),
        "packed_jar": attr.string(),
    },
)

def resource_group_jars_test(name):
    _resource_group(
        name = name + "_jar_group",
        gives_jar = True,
        testonly = True,
        tags = ["manual"],
    )
    _resource_group(
        name = name + "_directory_group",
        testonly = True,
        tags = ["manual"],
    )
    jvm_library(
        name = name + "_library",
        srcs = [],
        resource_jars = [
            ":" + name + "_jar_group",
            ":" + name + "_directory_group",
        ],
        testonly = True,
        tags = ["manual"],
        use_rules_kotlin_backend = True,
    )
    _resource_group_jars_test(
        name = name,
        size = "small",
        library = ":" + name + "_library",
        jars = [":%s_library_resource_group_jars_%d" % (name, index) for index in range(2)],
        expected_jars = [
            name + "_jar_group.jar",
            name + "_library_resource_group_jars_1.jar",
        ],
        expected_group_directories = [
            name + "_jar_group_directory",
            name + "_directory_group_directory",
        ],
        packed_directory = name + "_directory_group_directory",
        packed_jar = name + "_library_resource_group_jars_1.jar",
    )
