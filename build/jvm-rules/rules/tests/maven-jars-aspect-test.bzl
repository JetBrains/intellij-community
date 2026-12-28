load("@bazel_skylib//rules:copy_file.bzl", "copy_file")
load("@rules_java//java:defs.bzl", "java_library")
load("//:jvm.bzl", "jvm_import")
load("//:maven-jar.bzl", "MavenJarsInfo", "maven_coordinates_from_url", "maven_jar_file", "maven_jars_aspect")

visibility("private")

def _fake_jar_impl(ctx):
    jar = ctx.actions.declare_file(ctx.label.name + ".jar")

    # An analysis test runs no action.
    ctx.actions.run(executable = "false", outputs = [jar])
    return [DefaultInfo(files = depset([jar]))]

_fake_jar = rule(
    doc = "A jar file that the analysis test never builds.",
    implementation = _fake_jar_impl,
)

def _maven_jars_aspect_test_impl(ctx):
    failures = []
    expected = json.decode(ctx.attr.expected)
    for target in ctx.attr.targets:
        label = str(target.label)
        actual = sorted([
            "%s %s %s" % (jar.coordinates, jar.sha256, jar.url)
            for jar in target[MavenJarsInfo].jars.to_list()
        ])
        expected_jars = sorted(expected.get(target.label.name, []))
        if actual != expected_jars:
            failures.append("%s gives %s, expected %s" % (label, actual, expected_jars))

    for url, coordinates in json.decode(ctx.attr.expected_url_coordinates).items():
        actual = maven_coordinates_from_url(url)
        if actual != coordinates:
            failures.append("%s gives the coordinates %s, expected %s" % (url, actual, coordinates))

    return [AnalysisTestResultInfo(
        success = not failures,
        message = "\n".join(failures) if failures else "Each target gives the Maven jars that it ships",
    )]

_maven_jars_aspect_test = rule(
    implementation = _maven_jars_aspect_test_impl,
    analysis_test = True,
    attrs = {
        "targets": attr.label_list(aspects = [maven_jars_aspect]),
        # JSON object: target name to a list of "coordinates sha256 url".
        "expected": attr.string(),
        # JSON object: jar URL to its coordinates.
        "expected_url_coordinates": attr.string(),
    },
)

_CENTRAL = "https://repo1.maven.org/maven2/"

def _maven_jar(name, group, artifact, version, classifier = None):
    file_name = artifact + "-" + version + ("-" + classifier if classifier else "") + ".jar"
    url = _CENTRAL + group.replace(".", "/") + "/" + artifact + "/" + version + "/" + file_name
    coordinates = group + ":" + artifact + ":" + version + (":" + classifier if classifier else "")
    sha256 = "sha256-of-" + file_name
    _fake_jar(
        name = name + "_jar",
        testonly = True,
        tags = ["manual"],
    )
    maven_jar_file(
        name = name,
        src = ":" + name + "_jar",
        coordinates = coordinates,
        sha256 = sha256,
        url = url,
        testonly = True,
        tags = ["manual"],
    )
    return "%s %s %s" % (coordinates, sha256, url)

def maven_jars_aspect_test(name):
    """Checks MavenJarsInfo for the target shapes of `lib/BUILD.bazel`.

    The shapes are a `jvm_import`, a `java_library` that exports several imports, and a `copy_file`.
    The test also checks that a source jar does not count, and that the coordinates come from a jar URL.
    """
    core = _maven_jar(name + "_core", "com.example.group", "core", "1.0")
    _maven_jar(name + "_core_sources", "com.example.group", "core", "1.0", classifier = "sources")
    transport = _maven_jar(name + "_transport", "com.example.group", "transport", "1.0")
    native = _maven_jar(name + "_native", "com.example", "native", "2.1", classifier = "linux-x86_64")
    jvm_import(
        name = name + "_core_import",
        jar = ":" + name + "_core",
        source_jar = ":" + name + "_core_sources",
        testonly = True,
        tags = ["manual"],
    )
    jvm_import(
        name = name + "_transport_import",
        jar = ":" + name + "_transport",
        testonly = True,
        tags = ["manual"],
    )
    java_library(
        name = name + "_two_jars",
        exports = [
            ":" + name + "_core_import",
            ":" + name + "_transport_import",
        ],
        testonly = True,
        tags = ["manual"],
    )
    copy_file(
        name = name + "_native_copy",
        src = ":" + name + "_native",
        out = name + "_native_copy.jar",
        allow_symlink = True,
        testonly = True,
        tags = ["manual"],
    )
    _fake_jar(
        name = name + "_local",
        testonly = True,
        tags = ["manual"],
    )
    jvm_import(
        name = name + "_local_import",
        jar = ":" + name + "_local",
        testonly = True,
        tags = ["manual"],
    )
    _maven_jars_aspect_test(
        name = name,
        size = "small",
        targets = [
            ":" + name + "_core_import",
            ":" + name + "_two_jars",
            ":" + name + "_native_copy",
            ":" + name + "_local_import",
        ],
        expected = json.encode({
            name + "_core_import": [core],
            name + "_two_jars": [core, transport],
            name + "_native_copy": [native],
        }),
        expected_url_coordinates = json.encode({
            "https://repo1.maven.org/maven2/com/github/hypfvieh/dbus-java-core/5.2.2/dbus-java-core-5.2.2.jar": "com.github.hypfvieh:dbus-java-core:5.2.2",
            "https://cache-redirector.jetbrains.com/maven-central/com/google/code/findbugs/jsr305/3.0.2/jsr305-3.0.2-sources.jar": "com.google.code.findbugs:jsr305:3.0.2:sources",
            "https://cache-redirector.jetbrains.com/dl.google.com/dl/android/maven2/com/android/tools/build/aapt2-proto/8.1.0-10154469/aapt2-proto-8.1.0-10154469.jar": "com.android.tools.build:aapt2-proto:8.1.0-10154469",
            "https://cache-redirector.jetbrains.com/maven/ultimate-public/org/jetbrains/intellij/deps/jna/5.17.0/jna-5.17.0-linux-x86_64.jar": "org.jetbrains.intellij.deps:jna:5.17.0:linux-x86_64",
        }),
    )
