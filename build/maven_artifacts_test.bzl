"""Checks what `maven_artifacts` reads from the module graph."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts")
load("@rules_java//java:defs.bzl", "java_library")
load("@rules_jvm//:jvm.bzl", "jvm_import", "jvm_library", "jvm_provided_library")
load("@rules_jvm//:maven-jar.bzl", "maven_jar_file")
load(":maven_artifacts_rules.bzl", "maven_artifacts")

def _manifest_test_impl(ctx):
    env = analysistest.begin(ctx)
    manifest = [
        action
        for action in analysistest.target_actions(env)
        if action.outputs.to_list()[0].basename.endswith(".manifest")
    ][0]
    lines = [line for line in manifest.content.splitlines() if line.split("=")[0] in ctx.attr.keys]
    asserts.equals(env, ctx.attr.lines, lines, "lines of the manifest")
    return analysistest.end(env)

_manifest_test = analysistest.make(
    _manifest_test_impl,
    attrs = {"keys": attr.string_list(), "lines": attr.string_list()},
)

def _failure_test_impl(ctx):
    env = analysistest.begin(ctx)
    asserts.expect_failure(env, ctx.attr.message)
    return analysistest.end(env)

_failure_test = analysistest.make(
    _failure_test_impl,
    attrs = {"message": attr.string()},
    expect_failure = True,
)

def maven_artifacts_test_suite(name):
    """Registers the tests of `maven_artifacts`."""
    for library in ["exported", "used", "provided", "local"]:
        native.genrule(name = "%s_%s_file" % (name, library), outs = ["%s_%s.jar" % (name, library)], cmd = "touch $@", tags = ["manual"])
        maven_jar_file(
            name = "%s_%s_jar" % (name, library),
            src = "%s_%s.jar" % (name, library),
            coordinates = "org.sample:%s:1.0" % library,
            sha256 = "0",
            tags = ["manual"],
            url = "https://repo1.maven.org/maven2/%s.jar" % library,
        )
        jvm_import(
            name = "%s_%s" % (name, library),
            # A jar that no repository rule describes is in no Maven repository.
            jar = "%s_%s%s" % (name, library, ".jar" if library == "local" else "_jar"),
            tags = ["manual"],
        )
    jvm_provided_library(name = name + "_compile_only", lib = ":%s_provided" % name)

    def module(suffix, module_name = None, **kwargs):
        jvm_library(
            name = name + suffix,
            module_name = module_name or "intellij.sample" + suffix.replace("_", "."),
            srcs = [],
            tags = ["manual"],
            **kwargs
        )

    module("_runtime", runtime_deps = [":%s_local" % name])
    module("_core", exports = [":%s_exported" % name])
    module(
        "_app",
        exports = [":%s_core" % name],
        runtime_deps = [":%s_runtime" % name],
        deps = [":%s_core" % name, ":%s_used" % name, ":%s_compile_only" % name],
    )
    maven_artifacts(
        name = name + "_artifacts",
        modules = [":%s_app" % name],
        modules_with_sources = ["intellij.sample.core"],
        scrambled_modules = ["intellij.license"],
        tags = ["manual"],
    )
    _manifest_test(
        name = name,
        keys = ["public", "scrambled", "module", "publishes_sources", "compile", "runtime"],
        lines = [
            "public=intellij.sample.app",
            "scrambled=intellij.license",
            "module=intellij.sample.core",
            "publishes_sources=true",
            "compile=library org.sample:exported:1.0",
            "module=intellij.sample.runtime",
            "publishes_sources=false",
            "runtime=local_library %s" % Label("//build:%s_local" % name),
            "module=intellij.sample.app",
            "publishes_sources=false",
            "compile=module intellij.sample.core",
            "runtime=library org.sample:used:1.0",
            "runtime=module intellij.sample.runtime",
        ],
        target_under_test = ":%s_artifacts" % name,
    )

    # The rule names these modules itself.
    module("_resolver", module_name = "intellij.codeowners.runtime.resolver")
    module("_zstd", module_name = "intellij.libraries.zstd.jni", exports = [":%s_exported" % name])
    jvm_provided_library(name = name + "_zstd_compile_only", lib = ":%s_zstd" % name)
    module("_benchmark", module_name = "intellij.tools.ide.metrics.benchmark", deps = [":%s_core" % name, ":%s_resolver" % name])
    module("_downloader", module_name = "intellij.platform.buildScripts.downloader", deps = [":%s_zstd_compile_only" % name])
    maven_artifacts(
        name = name + "_exception_artifacts",
        modules = [":%s_benchmark" % name, ":%s_downloader" % name],
        tags = ["manual"],
    )
    _manifest_test(
        name = name + "_exceptions",
        keys = ["module", "compile", "runtime"],
        lines = [
            "module=intellij.sample.core",
            "compile=library org.sample:exported:1.0",
            "module=intellij.tools.ide.metrics.benchmark",
            "runtime=module intellij.sample.core",
            "module=intellij.libraries.zstd.jni",
            "compile=library org.sample:exported:1.0",
            "module=intellij.platform.buildScripts.downloader",
            "runtime=module intellij.libraries.zstd.jni",
        ],
        target_under_test = ":%s_exception_artifacts" % name,
    )

    module("_stale", module_name = "intellij.tools.ide.metrics.benchmark", deps = [":%s_core" % name])
    java_library(name = name + "_mixed_exports", exports = [":%s_core" % name, ":%s_used" % name], tags = ["manual"])
    module("_mixed", deps = [":%s_mixed_exports" % name])
    for suffix, message in {
        "_mixed": "A POM can state one module or the jars of a library, and not both",
        "_stale": "intellij.tools.ide.metrics.benchmark has no such dependency: intellij.codeowners.runtime.resolver",
    }.items():
        maven_artifacts(name = name + suffix + "_artifacts", modules = [":" + name + suffix], tags = ["manual"])
        _failure_test(name = name + suffix + "_fails", message = message, target_under_test = ":%s_artifacts" % (name + suffix))
