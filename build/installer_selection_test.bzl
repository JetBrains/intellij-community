"""Checks the choice of `installer_selection.bzl` on the installer inputs of the open-source products.

`./installers.cmd` gives Bazel the choice, and the GitHub runner has no space for the installers that the build does not publish.
"""

load(":host_platforms.bzl", "HOST_PLATFORMS")
load(":installer_selection_testing.bzl", "make_installer_inputs_test")

_all_test = make_installer_inputs_test()
_linux_test = make_installer_inputs_test(
    skip_steps = ["search_index"],
    target_arch = "x64",
    target_os = "linux",
)
_windows_test = make_installer_inputs_test(skip_steps = ["windows_exe_installer"], target_os = "windows")

def installer_selection_test_suite(name):
    """Registers the tests on the inputs of IntelliJ IDEA Community and PyCharm Community."""
    graph = "//build/dist-products/idea:idea_community_installer_input_graph"
    _all_test(
        name = name + "_all",
        size = "small",
        absent = ["_cross_platform_zip", "_published_plugins"],
        platforms = HOST_PLATFORMS,
        prefix = "idea_community",
        present = [
            "_installer_mac_sit_",
            "_installer_mac_zip_",
            "_installer_win_exe_windows_aarch64",
            "_installer_win_exe_windows_x64",
            "idea_community_searchable_options",
        ],
        target_under_test = graph,
    )
    _linux_test(
        name = name + "_linux",
        size = "small",
        absent = ["darwin_", "idea_community_searchable_options", "linux_aarch64", "windows_"],
        platforms = ["linux_x64"],
        prefix = "idea_community",
        present = ["_installer_linux_archive_linux_x64"],
        target_under_test = graph,
    )
    _windows_test(
        name = name + "_windows",
        size = "small",
        absent = ["_linux_archive", "_mac_sit", "_mac_zip", "_win_exe_"],
        platforms = ["windows_aarch64", "windows_x64"],
        prefix = "idea_community",
        present = ["_installer_win_zip_"],
        target_under_test = graph,
    )
    _linux_test(
        name = name + "_published_plugins",
        size = "small",
        absent = ["_plugin_intellij.webp_darwin", "_plugin_intellij.webp_windows"],
        platforms = ["linux_x64"],
        prefix = "pycharm_community",
        present = ["_installer_published_plugins", "_plugin_intellij.webp_linux_x64"],
        target_under_test = "//python/build/dist:pycharm_community_installer_input_graph",
    )
    native.test_suite(
        name = name,
        tests = [name + suffix for suffix in ["_all", "_linux", "_windows", "_published_plugins"]],
    )
