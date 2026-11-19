load("@rules_java//java:defs.bzl", "JavaInfo")
load("//:jvm.bzl", "jvm_library")

visibility("private")

_RuleKindInfo = provider(fields = ["kind"])

def _rule_kind_aspect_impl(_target, ctx):
    return [_RuleKindInfo(kind = ctx.rule.kind)]

_rule_kind_aspect = aspect(implementation = _rule_kind_aspect_impl)

def _module_target_test_impl(ctx):
    library = ctx.attr.library
    jar_name = library.label.name + ".jar"
    package_directory = "/" + library.label.package
    failures = []

    jars = [file for file in library[DefaultInfo].files.to_list() if file.basename == jar_name]
    if len(jars) != 1:
        failures.append("The library must give one %s, it gives %s" % (jar_name, [jar.path for jar in jars]))
    else:
        jar = jars[0]
        if not jar.dirname.endswith(package_directory):
            failures.append("%s must be in the directory of the package, it is in %s" % (jar_name, jar.dirname))
        resource_jar = ctx.attr.resource_jar[DefaultInfo].files.to_list()[0]
        if jar.root.path != resource_jar.root.path:
            failures.append("The library and its resource jar must have one configuration: %s != %s" % (jar.root.path, resource_jar.root.path))

    # A test runner takes the classes of a test from the jars in the directory of its package.
    for jar in library[JavaInfo].runtime_output_jars:
        if not jar.dirname.endswith(package_directory):
            failures.append("The runtime jar %s must be in the directory of the package" % jar.path)

    # The IDE Bazel plugin knows a module by the kind of its rule.
    kind = library[_RuleKindInfo].kind
    if kind != ctx.attr.expected_kind:
        failures.append("The rule kind of the library is %s, expected %s" % (kind, ctx.attr.expected_kind))

    return [AnalysisTestResultInfo(
        success = not failures,
        message = "\n".join(failures) if failures else "The library has the expected jar, configuration and rule kind",
    )]

_module_target_test = rule(
    implementation = _module_target_test_impl,
    analysis_test = True,
    attrs = {
        "library": attr.label(providers = [JavaInfo], aspects = [_rule_kind_aspect]),
        "resource_jar": attr.label(),
        "expected_kind": attr.string(),
    },
)

def module_target_test(name, use_rules_kotlin_backend):
    jvm_library(
        name = name + "_library",
        srcs = [],
        # The rules_kotlin backend gives a library without sources and resources the empty jar of rules_kotlin.
        # With a resource, the library has its own runtime jar on that backend too.
        resources = ["BUILD.bazel"] if use_rules_kotlin_backend else [],
        testonly = True,
        tags = ["manual"],
        use_rules_kotlin_backend = use_rules_kotlin_backend,
    )
    _module_target_test(
        name = name,
        size = "small",
        library = ":" + name + "_library",
        resource_jar = ":" + name + "_library_resource_jar",
        expected_kind = "kt_jvm_library" if use_rules_kotlin_backend else "_jvm_library_jps",
    )
