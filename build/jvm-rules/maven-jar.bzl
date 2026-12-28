load("@bazel_tools//tools/build_defs/repo:cache.bzl", "DEFAULT_CANONICAL_ID_ENV", "get_default_canonical_id")
load("@bazel_tools//tools/build_defs/repo:utils.bzl", "get_auth")

# Maven coordinates, SHA-256 and URL of one jar downloaded by http_file of maven-jar.bzl.
MavenJarInfo = provider(
    doc = "Maven coordinates, SHA-256 and URL of a jar downloaded by http_file of maven-jar.bzl.",
    fields = ["coordinates", "sha256", "url"],
)

# MavenJarInfo providers reachable from a target through jar, exports and src.
MavenJarsInfo = provider(
    doc = "Set of MavenJarInfo providers reachable from a target through jar, exports and src.",
    fields = ["jars"],
)

_MAVEN_REPOSITORY_PREFIXES = [
    "https://repo1.maven.org/maven2/",
    "https://cache-redirector.jetbrains.com/maven-central/",
    "https://cache-redirector.jetbrains.com/maven/ultimate-public/",
    "https://cache-redirector.jetbrains.com/maven/ultimate-private/",
    "https://cache-redirector.jetbrains.com/dl.google.com/dl/android/maven2/",
    "https://cache-redirector.jetbrains.com/repo.gradle.org/gradle/libs-releases/",
]

_MAVEN_JAR_BUILD = """\
load("@rules_jvm//:maven-jar.bzl", "maven_jar_file")

package(default_visibility = ["//visibility:public"])

maven_jar_file(
    name = "file",
    src = "{jar}",
    coordinates = "{coordinates}",
    sha256 = "{sha256}",
    url = "{url}",
)
"""

def maven_coordinates_from_url(url):
    """Returns `group:artifact:version[:classifier]` of a jar URL in a known Maven repository."""
    prefix = None
    for candidate in _MAVEN_REPOSITORY_PREFIXES:
        if url.startswith(candidate):
            prefix = candidate
            break
    if prefix == None:
        fail("http_file: unknown Maven repository for url " + url)

    segments = url[len(prefix):].split("/")
    if len(segments) < 4:
        fail("http_file: url does not follow the Maven layout: " + url)

    file_name = segments[-1]
    version = segments[-2]
    artifact = segments[-3]
    group = ".".join(segments[:-3])
    base = artifact + "-" + version

    if file_name == base + ".jar":
        return group + ":" + artifact + ":" + version
    if file_name.startswith(base + "-") and file_name.endswith(".jar"):
        classifier = file_name[len(base) + 1:-len(".jar")]
        return group + ":" + artifact + ":" + version + ":" + classifier
    fail("http_file: file name does not match artifact and version: " + url)

def _maven_http_file_impl(ctx):
    url = ctx.attr.url
    if not ctx.attr.sha256:
        fail("http_file requires a non-empty sha256 for url " + url)
    urls = [url]
    coordinates = maven_coordinates_from_url(url)

    ctx.download(
        urls,
        "file/" + ctx.attr.downloaded_file_path,
        ctx.attr.sha256,
        canonical_id = get_default_canonical_id(ctx, urls),
        auth = get_auth(ctx, urls),
    )

    ctx.file("file/BUILD", _MAVEN_JAR_BUILD.format(
        jar = ctx.attr.downloaded_file_path,
        coordinates = coordinates,
        sha256 = ctx.attr.sha256,
        url = url,
    ))

    # The SHA-256 fixes the content, so Bazel may keep the repository in the shared repository contents cache.
    return ctx.repo_metadata(reproducible = True)

# Downloads a Maven jar like the `http_file` of `@bazel_tools` and exposes its coordinates, SHA-256 and URL as MavenJarInfo.
# The name is `http_file` because Bazel puts the rule name into the repository directory (`lib++http_file+...`).
# The build scripts and `build/bazel-targets.json` depend on that directory name.
http_file = repository_rule(
    implementation = _maven_http_file_impl,
    attrs = {
        "sha256": attr.string(mandatory = True),
        "url": attr.string(mandatory = True),
        "downloaded_file_path": attr.string(mandatory = True),
        "netrc": attr.string(doc = "Location of the .netrc file to use for authentication"),
        "auth_patterns": attr.string_dict(),
    },
    environ = [DEFAULT_CANONICAL_ID_ENV],
)

def _maven_jar_file_impl(ctx):
    return [
        DefaultInfo(files = depset([ctx.file.src])),
        MavenJarInfo(
            coordinates = ctx.attr.coordinates,
            sha256 = ctx.attr.sha256,
            url = ctx.attr.url,
        ),
    ]

maven_jar_file = rule(
    implementation = _maven_jar_file_impl,
    attrs = {
        "src": attr.label(allow_single_file = [".jar"], mandatory = True),
        "coordinates": attr.string(mandatory = True),
        "sha256": attr.string(mandatory = True),
        "url": attr.string(mandatory = True),
    },
)

def _maven_jars_aspect_impl(target, ctx):
    direct = []
    if MavenJarInfo in target:
        direct.append(target[MavenJarInfo])

    transitive = []
    for attr_name in ["jar", "exports", "src"]:
        if not hasattr(ctx.rule.attr, attr_name):
            continue
        attr_value = getattr(ctx.rule.attr, attr_name)
        deps = attr_value if type(attr_value) == "list" else [attr_value]
        for dep in deps:
            if dep and MavenJarsInfo in dep:
                transitive.append(dep[MavenJarsInfo].jars)

    return [MavenJarsInfo(jars = depset(direct = direct, transitive = transitive))]

# The aspect also goes through `packed_deps` of an `ij_plugin_module`. So an aspect that requires this one can read the
# `MavenJarsInfo` of each packed library. The module itself gives no jar of `packed_deps`, because it is no library.
maven_jars_aspect = aspect(
    implementation = _maven_jars_aspect_impl,
    attr_aspects = ["jar", "exports", "src", "packed_deps"],
    # A jar file label is an output of a `copy_file` target.
    apply_to_generating_rules = True,
)
