"""The downloads of the platform layout: the JBR of IDE Starter, the bundled runtime, the restart helper and the launcher.

`build/dependencies/dependencies.properties` pins every version. The Marketplace list of broken plugins is no download:
a CI build provides the file, see `broken_plugins`.
"""

load(":download_helpers.bzl", "INTELLIJ_BUILD_DEPENDENCIES_URL", "INTELLIJ_DEPENDENCIES_URL", "INTELLIJ_JBR_URL", "JBR_OS_SUFFIX", "maven_url", "pinned", "read_properties")
load(":download_rules.bzl", "download_repo", "extracted_download_repo")
load(":host_platforms.bzl", "HOST_PLATFORMS", "platform_parts")

_DEPENDENCIES = Label("//build:dependencies/dependencies.properties")

def _runtime_build_parts(runtime_build):
    major_version, separator, build_number = runtime_build.partition("b")
    if not separator or not major_version or not build_number:
        fail("'runtimeBuild' does not match '<update>b<build_number>': '%s'" % runtime_build)
    return struct(version = major_version, build_number = build_number)

def _jbr_archive_root(prefix, platform, runtime_build):
    parts = platform_parts(platform)
    build = _runtime_build_parts(runtime_build)
    return "%s%s-%s-%s-b%s" % (prefix, build.version, JBR_OS_SUFFIX[parts.os], parts.arch, build.build_number)

# JBRResolver.jbrArchiveFileName
def jbr_url(platform, runtime_build):
    return "%s/%s.tar.gz" % (INTELLIJ_JBR_URL, _jbr_archive_root("jbrsdk-", platform, runtime_build))

def jbr_runtime_archive_root(platform, runtime_build):
    """The one root directory of the [jbr_runtime_url] archive, such as `jbr-25.0.4.1-osx-aarch64-b635.70`."""
    return _jbr_archive_root("jbr-", platform, runtime_build)

# BundledRuntimeImpl.archiveName
def jbr_runtime_url(platform, runtime_build):
    """The vanilla runtime that a production distribution bundles as `jbr`, for one [HOST_PLATFORMS] entry."""
    return "%s/%s.tar.gz" % (INTELLIJ_JBR_URL, jbr_runtime_archive_root(platform, runtime_build))

# WinExeInstallerBuilder.prepareNsis
def nsis_url(artifact, version):
    """The combined NSIS or NSISBI compiler archive URL for `version`."""
    return "%s/org/jetbrains/intellij/deps/%s/%s-%s.zip" % (
        INTELLIJ_BUILD_DEPENDENCIES_URL,
        artifact.lower(),
        artifact,
        version,
    )

# The environment variable with the absolute path of the Marketplace list `brokenPlugins.json`. An installer build of
# TeamCity downloads the list before the Bazel step and passes the path with `--repo_env`.
_BROKEN_PLUGINS_PROVIDED_AT = "BROKEN_PLUGINS_PROVIDED_AT"

def _broken_plugins_impl(repository_ctx):
    path = repository_ctx.getenv(_BROKEN_PLUGINS_PROVIDED_AT, "")
    srcs = []
    if path:
        source = repository_ctx.path(path)
        if not source.exists or source.is_dir:
            fail("%s names no file: %s" % (_BROKEN_PLUGINS_PROVIDED_AT, path))
        repository_ctx.watch(source)
        repository_ctx.symlink(source, "brokenPlugins.json")
        srcs = ["brokenPlugins.json"]
    repository_ctx.file("BUILD.bazel", """package(default_visibility = ["//visibility:public"])

filegroup(
    name = "list",
    srcs = %s,
)
""" % repr(srcs))

broken_plugins = repository_rule(
    doc = """The Marketplace list `brokenPlugins.json` that a CI build provides, or no file.

    The `list` filegroup holds the file of `BROKEN_PLUGINS_PROVIDED_AT`, and nothing when the variable is not set. The
    product files action of an installer writes `bin/brokenPlugins.db` from it, as `buildBrokenPlugins` does. The
    repository reads no network, and a local build gets no list.
    """,
    implementation = _broken_plugins_impl,
)

# The environment variable with the absolute path of `help/plugin-resources`. An installer build of TeamCity extracts
# the offline help resources before the Bazel step and passes the path with `--repo_env`.
_HELP_PLUGIN_RESOURCES_PROVIDED_AT = "HELP_PLUGIN_RESOURCES_PROVIDED_AT"

def _help_plugin_resources_impl(repository_ctx):
    path = repository_ctx.getenv(_HELP_PLUGIN_RESOURCES_PROVIDED_AT, "")
    srcs = "[]"
    if path:
        source = repository_ctx.path(path)
        if source.exists and not source.is_dir:
            fail("%s names no directory: %s" % (_HELP_PLUGIN_RESOURCES_PROVIDED_AT, path))
        app_js = source.get_child("topics", "app.js")
        repository_ctx.watch(app_js)
        if app_js.exists:
            if app_js.is_dir:
                fail("%s/topics/app.js is a directory" % path)
            repository_ctx.symlink(source, "resources")
            srcs = """glob(
        [
            "resources/topics/**",
            "resources/images/**",
            "resources/zh-cn/topics/**",
        ],
        allow_empty = True,
    )"""
    repository_ctx.file("BUILD.bazel", """package(default_visibility = ["//visibility:public"])

filegroup(
    name = "resources",
    srcs = %s,
)
""" % srcs)

help_plugin_resources = repository_rule(
    doc = """The offline help resources directory that a CI build provides, or no files.

    The `resources` filegroup holds `topics/**`, `images/**`, and `zh-cn/topics/**` from
    `HELP_PLUGIN_RESOURCES_PROVIDED_AT` when `topics/app.js` exists there, and nothing otherwise. Local builds and CI
    builds without offline help resources skip the help plugin without running `HelpIndexer`.
    """,
    implementation = _help_plugin_resources_impl,
)

def _platform_downloads_impl(module_ctx):
    dependencies = read_properties(module_ctx, _DEPENDENCIES)

    # NativeBinaryDownloader.getFileWatcher - one archive with `<os>-<arch>/<library>` for all six platforms.
    # The platform assets place each library in `bin`.
    fsnotifier_url = maven_url(
        INTELLIJ_DEPENDENCIES_URL,
        "org.jetbrains.intellij.deps",
        "fsnotifier",
        pinned(dependencies, _DEPENDENCIES, "fsnotifierBuild"),
        "tar.gz",
    )
    extracted_download_repo(
        name = "fsnotifier_extracted",
        url = fsnotifier_url,
    )

    # NativeBinaryDownloader.getRestarter - one archive carrying `<os>-<arch>/restarter` for every platform,
    # so it is fetched once for all six. Every distribution's `bin` copies it, a dev one included.
    restarter_url = maven_url(
        INTELLIJ_DEPENDENCIES_URL,
        "org.jetbrains.intellij.deps",
        "restarter",
        pinned(dependencies, _DEPENDENCIES, "restarterBuild"),
        "tar.gz",
    )
    download_repo(
        name = "restarter",
        urls = [restarter_url],
    )

    # The same archive, unpacked. The platform layout declares `bin/restarter` out of it (`PlatformLayout.withRestarter`),
    # and the `platform_assets` component of a split distribution places the file from this repository.
    extracted_download_repo(
        name = "restarter_extracted",
        url = restarter_url,
    )

    # NativeBinaryDownloader.getLauncher - one archive with the native launcher of every platform, unpacked.
    # The plan states the launcher facts of each product. The `platform_assets` component of a split distribution
    # derives the files from them (`_launcher_files`) and places each one from this repository.
    extracted_download_repo(
        name = "launcher_extracted",
        url = maven_url(
            INTELLIJ_DEPENDENCIES_URL,
            "org.jetbrains.intellij.deps",
            "launcher",
            pinned(dependencies, _DEPENDENCIES, "launcherBuild"),
            "tar.gz",
        ),
    )

    runtime_build = pinned(dependencies, _DEPENDENCIES, "runtimeBuild")
    for platform in HOST_PLATFORMS:
        # The JBR that IDE Starter launches an IDE under test on
        download_repo(
            name = "jbr_%s" % platform,
            urls = [jbr_url(platform, runtime_build)],
        )

        # BundledRuntimeImpl.archiveName. The runtime that a production distribution bundles as `jbr`, unpacked.
        # A Windows target gives a file no executable bit, so only a macOS or Linux runtime records its list.
        extracted_download_repo(
            name = "jbr_runtime_%s_extracted" % platform,
            url = jbr_runtime_url(platform, runtime_build),
            strip_prefix = jbr_runtime_archive_root(platform, runtime_build),
            excludes = ["**/.DS_Store"],
            executable_list = platform_parts(platform).os != "windows",
            archive_checksums = True,
            archive_version = runtime_build,
            patronus_filegroups_only = True,
        )

    broken_plugins(name = "broken_plugins")
    help_plugin_resources(name = "help_plugin_resources")

    # WinExeInstallerBuilder.prepareNsis - stock NSIS and NSISBI (for installers over ~2 GiB), unpacked from `NSIS/`.
    extracted_download_repo(
        name = "nsis_extracted",
        url = nsis_url("NSIS", pinned(dependencies, _DEPENDENCIES, "nsisBuild")),
        strip_prefix = "NSIS",
    )
    extracted_download_repo(
        name = "nsisbi_extracted",
        url = nsis_url("NSISBI", pinned(dependencies, _DEPENDENCIES, "nsisbiBuild")),
        strip_prefix = "NSIS",
    )

    # the same watched inputs always produce the same repositories, so this stays out of MODULE.bazel.lock
    return module_ctx.extension_metadata(reproducible = True)

platform_downloads = module_extension(implementation = _platform_downloads_impl)
