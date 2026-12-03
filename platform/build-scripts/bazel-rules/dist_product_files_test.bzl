"""Analysis tests of the arguments that `dist_product_files` gives to its tool: the installer flags and the runtime module repository."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts")
load(":dist_product_files.bzl", "dist_product_files")

_BUILD_SETTINGS = "//platform/build-scripts/bazel-rules/ij-ide-build-settings:"
_PLUGIN_REPOSITORY_URL = "https://example.com/1:id/JB-plugins/plugins.xml,https://example.com/1:id/JB-plugins/auto-uploading/plugins.xml"

# The arguments that the installer flags decide.
_INSTALLER_OPTIONS = ["--build-date-seconds", "--git-revision", "--built-in-plugin-repository-url", "--runtime-module-repository"]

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
        str(Label(_BUILD_SETTINGS + "ide_git_revision")): "897abcac7e67d",
        str(Label(_BUILD_SETTINGS + "ide_built_in_plugin_repository_url")): _PLUGIN_REPOSITORY_URL,
    },
)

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
            "--git-revision=897abcac7e67d",
            "--built-in-plugin-repository-url=" + _PLUGIN_REPOSITORY_URL,
        ],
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
    native.test_suite(name = name, tests = [name + "_without_flags", name + "_with_flags", name + "_runtime_module_repository"])
