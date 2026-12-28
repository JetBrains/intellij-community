"""Analysis tests of the arguments that `dist_product_files` gives to its tool: the installer flags, the runtime module
repository and the license files."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts")
load(":dist_product_files.bzl", "dist_product_files")

_BUILD_SETTINGS = "//platform/build-scripts/bazel-rules/ij-ide-build-settings:"
_ARTIFACTS_URL = "https://example.com/1:id"
_COMMIT_HASH = "897abcac7e67d9c3f2b0a1e4d5c6b7a8f9e0d1c2"

# The arguments that the installer flags decide.
_INSTALLER_OPTIONS = ["--build-date-seconds", "--git-revision", "--plugin-repository-artifacts-url", "--runtime-module-repository"]

def _fixture_file_impl(ctx):
    file = ctx.actions.declare_file(ctx.attr.file_name)
    ctx.actions.write(file, "", is_executable = ctx.attr.executable)
    return [DefaultInfo(files = depset([file]), executable = file if ctx.attr.executable else None)]

_fixture_file = rule(
    implementation = _fixture_file_impl,
    attrs = {"file_name": attr.string(mandatory = True), "executable": attr.bool()},
)

_fixture_tool = rule(
    implementation = _fixture_file_impl,
    attrs = {"file_name": attr.string(mandatory = True), "executable": attr.bool(default = True)},
    executable = True,
)

def _arguments_test_impl(ctx):
    env = analysistest.begin(ctx)
    renders = [action for action in analysistest.target_actions(env) if action.mnemonic == "DistProductFiles"]
    asserts.equals(env, 1, len(renders), "one action renders the launch files")
    if renders:
        stated = [argument for argument in renders[0].argv if argument.split("=")[0] in _INSTALLER_OPTIONS]
        asserts.equals(env, ctx.attr.expected, stated)
    return analysistest.end(env)

_ATTRS = {"expected": attr.string_list()}

_arguments_test = analysistest.make(_arguments_test_impl, attrs = _ATTRS)

_installer_arguments_test = analysistest.make(
    _arguments_test_impl,
    attrs = _ATTRS,
    config_settings = {
        str(Label(_BUILD_SETTINGS + "ide_build_date_in_seconds")): "1796270700",
        str(Label(_BUILD_SETTINGS + "ide_git_revision")): _COMMIT_HASH,
        str(Label(_BUILD_SETTINGS + "ide_plugin_repository_artifacts_url")): _ARTIFACTS_URL,
    },
)

def _license_arguments_test_impl(ctx):
    env = analysistest.begin(ctx)
    for action in analysistest.target_actions(env):
        if action.mnemonic == "DistProductFiles":
            names = [argument.split("=")[0] for argument in action.argv]
            asserts.equals(env, ctx.attr.expected, [name for name in names if name in ctx.attr.expected])
            asserts.equals(env, 2, len([file for file in action.outputs.to_list() if file.basename.startswith("third-party-libraries.")]))
    return analysistest.end(env)

_license_arguments_test = analysistest.make(_license_arguments_test_impl, attrs = _ATTRS)

def dist_product_files_test_suite(name):
    """Declares the tests over one product files target whose inputs and tool are empty fixture files."""
    for file_name in ["model.json", "ApplicationInfo.xml", "idea.properties", "OpenedPackages.txt", "common.vmoptions"]:
        _fixture_file(name = name + "_" + file_name, file_name = name + "/" + file_name, tags = ["manual"])
    _fixture_tool(name = name + "_tool", file_name = name + "/tool", tags = ["manual"])
    files = name + "_files"
    dist_product_files(
        name = files,
        tags = ["manual"],
        tool = ":" + name + "_tool",
        model = ":" + name + "_model.json",
        platform = "linux_x64",
        application_info = ":" + name + "_ApplicationInfo.xml",
        idea_properties = ":" + name + "_idea.properties",
        opened_packages = ":" + name + "_OpenedPackages.txt",
        common_vm_options = ":" + name + "_common.vmoptions",
        build_txt = files + "/build.txt",
        idea_properties_out = files + "/idea.properties",
        vmoptions = files + "/vmoptions",
        product_info = files + "/product-info.json",
    )
    _arguments_test(
        name = name + "_without_flags",
        target_under_test = ":" + files,
        expected = ["--build-date-seconds=1767225600"],
    )
    _installer_arguments_test(
        name = name + "_with_flags",
        target_under_test = ":" + files,
        expected = [
            "--build-date-seconds=1796270700",
            "--git-revision=" + _COMMIT_HASH,
            "--plugin-repository-artifacts-url=" + _ARTIFACTS_URL,
        ],
    )
    ide_run_files = name + "_ide_run_files"
    dist_product_files(
        name = ide_run_files,
        tags = ["manual"],
        tool = ":" + name + "_tool",
        model = ":" + name + "_model.json",
        platform = "linux_x64",
        application_info = ":" + name + "_ApplicationInfo.xml",
        idea_properties = ":" + name + "_idea.properties",
        opened_packages = ":" + name + "_OpenedPackages.txt",
        common_vm_options = ":" + name + "_common.vmoptions",
        installer_stamps = False,
        build_txt = ide_run_files + "/build.txt",
        idea_properties_out = ide_run_files + "/idea.properties",
        vmoptions = ide_run_files + "/vmoptions",
        product_info = ide_run_files + "/product-info.json",
    )
    _installer_arguments_test(
        name = name + "_ide_run",
        target_under_test = ":" + ide_run_files,
        expected = ["--build-date-seconds=1796270700"],
    )
    repository_files = name + "_repository_files"
    dist_product_files(
        name = repository_files,
        tags = ["manual"],
        tool = ":" + name + "_tool",
        model = ":" + name + "_model.json",
        platform = "linux_x64",
        application_info = ":" + name + "_ApplicationInfo.xml",
        idea_properties = ":" + name + "_idea.properties",
        opened_packages = ":" + name + "_OpenedPackages.txt",
        common_vm_options = ":" + name + "_common.vmoptions",
        runtime_module_repository = True,
        build_txt = repository_files + "/build.txt",
        idea_properties_out = repository_files + "/idea.properties",
        vmoptions = repository_files + "/vmoptions",
        product_info = repository_files + "/product-info.json",
    )
    _arguments_test(
        name = name + "_runtime_module_repository",
        target_under_test = ":" + repository_files,
        expected = ["--build-date-seconds=1767225600", "--runtime-module-repository"],
    )
    license_files = name + "_license_files"
    dist_product_files(
        name = license_files,
        tags = ["manual"],
        tool = ":" + name + "_tool",
        model = ":" + name + "_model.json",
        platform = "linux_x64",
        application_info = ":" + name + "_ApplicationInfo.xml",
        idea_properties = ":" + name + "_idea.properties",
        opened_packages = ":" + name + "_OpenedPackages.txt",
        common_vm_options = ":" + name + "_common.vmoptions",
        library_metadata = ":" + name + "_model.json",
        license_entries = [":" + name + "_model.json"],
        build_txt = license_files + "/build.txt",
        idea_properties_out = license_files + "/idea.properties",
        vmoptions = license_files + "/vmoptions",
        product_info = license_files + "/product-info.json",
        third_party_libraries_html = license_files + "/third-party-libraries.html",
        third_party_libraries_json = license_files + "/third-party-libraries.json",
    )
    _license_arguments_test(
        name = name + "_licenses",
        target_under_test = ":" + license_files,
        expected = ["--library-metadata", "--third-party-libraries-html-out", "--third-party-libraries-json-out", "--license-entries"],
    )
    native.test_suite(name = name, tests = [name + "_without_flags", name + "_with_flags", name + "_ide_run", name + "_runtime_module_repository", name + "_licenses"])
