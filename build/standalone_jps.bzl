"""The standalone JPS: the jars that run the external build of a project without an IDE."""

load("@bazel_skylib//rules:common_settings.bzl", "BuildSettingInfo")
load("@rules_java//java:defs.bzl", "JavaInfo")
load("@rules_jvm//:jvm.bzl", "jvm_platform_transition")
load("@rules_jvm//:maven-jar.bzl", "maven_jars_aspect")
load("@rules_kotlin//kotlin/internal:defs.bzl", _KtJvmInfo = "KtJvmInfo")
load("//platform/build-scripts/bazel-rules:content_module_jar.bzl", "declare_spans", "library_entries", "merge_order_jars", "module_output_jar", "pack_jar")
load("//platform/build-scripts/bazel-rules/ij-ide-build-settings:defs.bzl", "INSTALLER_STAMPS_ATTRS")
load(":ide_generated_resources.bzl", "ide_tree_zip")
load(":ide_installer_rules.bzl", "ARTIFACT_DIRECTORY_ATTRS", "write_artifact_directory")

visibility("public")

# The modules and the libraries of each jar, in merge order.
_JARS = {
    "aether-dependency-resolver.jar": ["//aether-dependency-resolver"],
    "eclipse.jar": ["@lib//:java-libraries-eclipse-ecj"],
    # `GroovyBuilder.getGroovyRtRoots` finds the Groovy jars by these names.
    "groovy.jar": [
        "//libraries/groovy",
        "@lib//:libraries-groovy-groovy",
    ],
    "idea_rt.jar": ["//java/java-runtime:rt"],
    "intellij.ant.jps.jar": ["//plugins/ant/jps-plugin:jps"],
    "intellij.devkit.jps.jar": ["//plugins/devkit/jps-plugin:jps"],
    "intellij.eclipse.common.jar": ["//plugins/eclipse/common-eclipse-util:common"],
    "intellij.eclipse.jps.jar": ["//plugins/eclipse/jps-plugin:jps"],
    "intellij.gradle.jps.jar": [
        "//plugins/gradle/jps-plugin:jps",
        "@lib//:gradle-jps-ant",
    ],
    "intellij.groovy.constants.rt.jar": ["//plugins/groovy/rt-constants:constants-rt"],
    "intellij.groovy.jps.jar": ["//plugins/groovy/jps-plugin:jps"],
    "intellij.groovy.rt.classLoader.jar": ["//plugins/groovy/rt/classLoader"],
    "intellij.groovy.rt.jar": ["//plugins/groovy/rt"],
    "intellij.java.guiForms.jps.jar": ["//plugins/ui-designer/jps-plugin:java-guiForms-jps"],
    "intellij.space.java.jps.jar": ["//plugins/space/jps-plugin:java-jps"],
    "java-langInjection-jps.jar": ["//java/langInjection/jps"],
    "jetbrains-annotations.jar": ["@lib//:libraries-jetbrains-annotations-jetbrains-annotations"],
    "jps-builders-6.jar": ["//build:build-javac-rt"],
    "jps-builders.jar": [
        "//platform/forms_rt:java-guiForms-rt",
        "//java/compiler/forms-compiler:java-guiForms-compiler",
        "//java/compiler/instrumentation-util",
        "//java/compiler/instrumentation-util-8:java-compiler-instrumentationUtil-java8",
        "//java/compiler/external-javac",
        "//jps/jps-builders:build",
        "//build:dependency-graph",
        "//jps/standalone-builder:tools-jps-build-standalone",
        "@lib//:platform-jps-build-qdox-java-parser",
    ],
    "jps-javac-extension.jar": ["@lib//:libraries-jps-javac-extension-jps-javac-extension"],
    "jps-launcher.jar": ["//jps/jps-launcher:build-launcher"],
    "jps-model.jar": [
        "//jps/model-api:model",
        "//jps/model-impl",
        "//jps/model-serialization",
    ],
    "kotlin-metadata.jar": ["@lib//:libraries-kotlin-metadata-kotlin-metadata"],
    "kotlin-stdlib.jar": ["@lib//:kotlin-stdlib"],
    "kotlinx-coroutines-core.jar": ["@lib//:libraries-kotlinx-coroutines-core-kotlinx-coroutines-core"],
    "log4j.jar": ["@lib//:log4_j"],
    "maven-jps.jar": ["//plugins/maven/jps"],
    "netty-codec-protobuf.jar": ["@lib//:libraries-netty-codec-protobuf-netty-codec-protobuf"],
    "platform-runtime-repository.jar": ["//platform/runtime/repository"],
    "slf4j-api.jar": ["@lib//:slf4j-api"],
    "util.jar": [
        "//platform/util",
        "//platform/util/multiplatform",
        "//platform/util-class-loader:util-classLoader",
        "//platform/util/base",
        "//platform/util/base/multiplatform",
        "//platform/util/xmlDom",
        "//platform/util/jdom",
        "//platform/tracing:tracing-rt",
        "//platform/util/diff",
        "//platform/util/rt-java8",
        "//platform/util/trove",
        "//platform/util/nanoxml",
        "//libraries/hash4j",
        "//libraries/caffeine",
        "//libraries/gson",
        "//libraries/fastutil",
        "//libraries/commons/lang3",
        "//libraries/commons/logging",
        "//libraries/commons/codec",
        "//libraries/aalto-xml",
        "//libraries/lz4",
        "//libraries/http-client",
        "//libraries/cli-parser",
        "//libraries/asm",
        "//libraries/jgoodies/forms",
        "//libraries/oro-matcher",
        "//libraries/plexus-utils",
        "//libraries/protobuf",
        "//libraries/netty/buffer",
        "//libraries/netty/codec-http:libraries-netty-codec-http",
        "//libraries/maven-resolver-provider",
        "@lib//:platform-util-trove-trove",
        "@lib//:libraries-hash4j-hash4j",
        "@lib//:libraries-caffeine-caffeine",
        "@lib//:libraries-gson-gson",
        "@lib//:libraries-fastutil-fastutil-min",
        "@lib//:libraries-commons-lang3-commons-lang3",
        "@lib//:libraries-commons-logging-commons-logging",
        "@lib//:libraries-commons-codec-commons-codec",
        "@lib//:libraries-aalto-xml-aalto-xml",
        "@lib//:libraries-lz4-lz4-java",
        "@lib//:libraries-http-client-http-client",
        "@lib//:libraries-cli-parser-cli-parser",
        "@lib//:libraries-asm-asm",
        "@lib//:libraries-jgoodies-forms-jgoodies-forms",
        "@lib//:libraries-oro-matcher-_oro_matcher",
        "@lib//:libraries-plexus-utils-plexus-utils",
        "@lib//:libraries-protobuf-protobuf",
        "@lib//:libraries-netty-buffer-netty-buffer",
        "@lib//:libraries-netty-codec-http-netty-codec-http",
        "@lib//:libraries-maven-resolver-provider-maven-resolver-provider",
    ],
    "util_rt.jar": ["//platform/util-rt"],
    "zstd-jni.jar": ["@lib//:libraries-zstd-jni-zstd-jni"],
}

# A jar with the classes of this module only, for the tests of the build process.
_TEST_JAR_MODULE = "//jps/jps-builders:build"

def _separate_jar_name(jar):
    """The name of a library jar that stays a jar of its own, else `None`.

    The build process loads the Maven jars from their own files, except `maven-artifact`. The name drops the version.
    """
    if not jar.basename.startswith("maven-") or jar.basename.startswith("maven-artifact"):
        return None
    parts = jar.basename.removesuffix(".jar").split("-")
    return "-".join([part for part in parts if not part[0].isdigit()]) + ".jar"

def _standalone_jps_directory_impl(ctx):
    modules = {}
    libraries = {}
    for target, jar_name in ctx.attr.modules.items():
        modules.setdefault(jar_name, []).append(target)
    for target, jar_name in ctx.attr.libraries.items():
        libraries.setdefault(jar_name, []).append(target)

    # The jars of each output jar. A Maven jar moves from its library to an output jar of its own.
    contents = {}
    for jar_name in modules.keys() + [name for name in libraries if name not in modules]:
        library_jars = []
        for jar in merge_order_jars(library_entries(ctx, libraries.get(jar_name, []))):
            separate = _separate_jar_name(jar)
            if separate:
                contents[separate] = struct(modules = [], library_jars = [jar])
            else:
                library_jars.append(jar)
        contents[jar_name] = struct(modules = modules.get(jar_name, []), library_jars = library_jars)
    contents[ctx.attr.test_jar] = struct(modules = [ctx.attr.test_jar_module], library_jars = [])

    files = []
    for jar_name, content in contents.items():
        stem = "%s_jars/%s" % (ctx.label.name, jar_name)
        output = ctx.actions.declare_file(stem)
        pack_jar(
            ctx,
            output = output,
            spans = declare_spans(ctx, stem),
            metadata = ctx.actions.declare_file(stem + ".metadata.json"),
            module_jars = [module_output_jar(target) for target in content.modules],
            library_jars = content.library_jars,
            merged_module_names = [target[_KtJvmInfo].module_name for target in content.modules],
            mnemonic = "PackStandaloneJpsJar",
            progress_message = "Packing %s of %%{label}" % jar_name,
        )
        files.append((jar_name, output))
    return write_artifact_directory(ctx, files = files)

_standalone_jps_directory = rule(
    doc = "The jars of the standalone JPS in one directory. A Maven jar of a library is a jar of its own.",
    implementation = _standalone_jps_directory_impl,
    attrs = {
        "libraries": attr.label_keyed_string_dict(
            doc = "Each library with the name of its jar.",
            providers = [[JavaInfo]],
            cfg = jvm_platform_transition,
            aspects = [maven_jars_aspect],
        ),
        "modules": attr.label_keyed_string_dict(doc = "Each module with the name of its jar.", providers = [_KtJvmInfo]),
        "test_jar": attr.string(doc = "The name of the jar of `test_jar_module`.", mandatory = True),
        "test_jar_module": attr.label(providers = [_KtJvmInfo], mandatory = True),
        "_packer": attr.label(default = "//platform/build-scripts/bazel-rules:content_module_packer", executable = True, cfg = "exec"),
        "_trace_spans": attr.label(default = "//platform/build-scripts/bazel-rules:trace_spans", providers = [BuildSettingInfo]),
    } | ARTIFACT_DIRECTORY_ATTRS | INSTALLER_STAMPS_ATTRS,
)

def standalone_jps(name, product_code, extra_modules = {}, visibility = None):
    """Declares `<name>`, the zip of the jars that run the external build of a project without an IDE.

    Args:
        name: the name of the zip target.
        product_code: the product code in the name of the test jar, such as `IU`.
        extra_modules: the modules of the product, as labels of its own repository, each with the name of its jar.
        visibility: the visibility of the zip.
    """
    modules = {}
    libraries = {}
    for jar_name, members in _JARS.items():
        for member in members:
            (libraries if member.startswith("@lib//") else modules)[Label(member)] = jar_name
    _standalone_jps_directory(
        name = name + "_directory",
        libraries = libraries,
        modules = modules | extra_modules,
        tags = ["manual"],
        test_jar = "jps-build-test-%s-@BUILD_NUMBER@.jar" % product_code,
        test_jar_module = Label(_TEST_JAR_MODULE),
    )
    ide_tree_zip(
        name = name,
        out = name + ".zip",
        tags = ["manual"],
        tree = ":%s_directory" % name,
        visibility = visibility,
    )
