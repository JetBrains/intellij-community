"""The launch files of a product, rendered by the tool `product-files` from the launch model of the product."""

load("@bazel_skylib//rules:common_settings.bzl", "BuildSettingInfo")
load("//platform/build-scripts/bazel-rules/ij-ide-build-settings:defs.bzl", "INSTALLER_STAMPS_ATTRS", "installer_stamps_execution_requirements")
load(":dist_build_date.bzl", "DIST_PINNED_BUILD_DATE_IN_SECONDS", "IDE_BUILD_DATE_ATTR", "ide_build_date_in_seconds")
load(":dist_content.bzl", "DistPlatformPayloadInfo")
load(":dist_tool_info.bzl", "dist_tool_inputs")

def _resources_directory(os, language_server):
    """The directory of `product-info.json` and `build.txt` in the home, with a trailing `/`, or `""` for the home.

    The production writers own the rule. `MacDistributionBuilder.productInfoPathPrefix` is `Resources/`, and `""` for a
    language server. `LinuxDistributionBuilder` and `WindowsDistributionBuilder` write both files at the root.
    """
    if os not in ("darwin", "linux", "windows"):
        fail("'%s' is not an OS token of platform_parts" % os)
    if os == "darwin" and not language_server:
        return "Resources/"
    return ""

def product_info_destination(os, language_server):
    """The path of `product-info.json` in a distribution, for an OS token of `platform_parts`.

    `MacDistributionBuilder.writeProductInfoFile` writes `Resources/product-info.json`, and the root for a language
    server. `LinuxDistributionBuilder.writeProductJsonFile` and `WindowsDistributionBuilder.writeProductJsonFile` write
    the root. The tool renders `vmOptionsFilePath` and `launcherPath` relative to the directory of this path, as
    production does. The path is relative to the home, see `home_prefix`.
    """
    return _resources_directory(os, language_server) + "product-info.json"

def build_txt_destination(os, language_server):
    """The path of `build.txt` in a distribution, for an OS token of `platform_parts`.

    `MacDistributionBuilder` writes `build.txt` beside `product-info.json`, so a macOS app has `Resources/build.txt`.
    `LinuxDistributionBuilder` and `WindowsDistributionBuilder` write it at the root. The path is relative to the home,
    see `home_prefix`.
    """
    return _resources_directory(os, language_server) + "build.txt"

def vm_options_file_name(os, base_file_name, language_server):
    """The name of the main vmoptions file in `bin/`, for an OS token of `platform_parts`.

    The rule is `vmOptionsFileName` of `ProductLaunchModel.kt`. macOS takes `<base>.vmoptions`. Linux takes
    `<base>64.vmoptions`, and Windows takes `<base>64.exe.vmoptions`. A language server gets no `64`, as
    `add64IfNeeded` decides.
    """
    if os not in ("darwin", "linux", "windows"):
        fail("'%s' is not an OS token of platform_parts" % os)
    if os == "darwin":
        return base_file_name + ".vmoptions"
    base = base_file_name if language_server else base_file_name + "64"
    return base + (".exe.vmoptions" if os == "windows" else ".vmoptions")

def home_prefix(os, language_server):
    """The directory of a distribution that holds the home of the IDE, for an OS token of `platform_parts`.

    The result is `Contents` for a macOS app and `""` for every other distribution. Production lays a macOS app out
    below `<name>.app/Contents`, and `MacDistributionBuilder.layoutMacCli` keeps `bin` of a language server at the
    root. The native launcher expects the `Contents` level on macOS. It strips that level to find the Toolbox-style
    vmoptions file `<app>.vmoptions` beside the app. Every destination of a component and of the placement is relative
    to the home.
    """
    if os not in ("darwin", "linux", "windows"):
        fail("'%s' is not an OS token of platform_parts" % os)
    if os == "darwin" and not language_server:
        return "Contents"
    return ""

# The files of the macOS app template below `Contents`, which `//platform/build-scripts:mac_app_template` holds. The
# rule checks this list against the template at analysis, so a new language fails until this list names it.
MAC_APP_FILES = [
    "Info.plist",
    "Resources/en.lproj/InfoPlist.strings",
    "Resources/ja.lproj/InfoPlist.strings",
    "Resources/ko.lproj/InfoPlist.strings",
    "Resources/zh-Hans.lproj/InfoPlist.strings",
    "Resources/zh-Hant.lproj/InfoPlist.strings",
]

def mac_app_icon_roles(icons):
    """The `mac_app_icons` value of a plan's `mac_bundle.icons`: each label with its roles, as `<role>:<name>,...`.

    `icons` maps an icon file name to `struct(release, eap)`. The release and the EAP icon can be one label.
    """
    roles = {}
    for name, labels in icons.items():
        for role, label in [("release", labels.release), ("eap", labels.eap)]:
            roles[label] = roles[label] + "," + role + ":" + name if label in roles else role + ":" + name
    return roles

def _mac_app_args(ctx, args, inputs, outputs):
    """Adds the macOS app template and icons to the action, or writes the declared files empty on another platform.

    A distribution of another OS places none of these files, so no build reads the empty files.
    """
    mac_files = ctx.outputs.mac_app_files
    template = ctx.files.mac_app_template
    if not mac_files:
        if template or ctx.attr.mac_app_icons:
            fail("%s: mac_app_template and mac_app_icons need mac_app_files" % ctx.label)
        return
    if not template:
        if ctx.attr.mac_app_icons:
            fail("%s: mac_app_icons needs mac_app_template" % ctx.label, attr = "mac_app_icons")
        for file in mac_files:
            ctx.actions.write(file, "")
        return
    info_plists = [file for file in mac_files if file.basename == MAC_APP_FILES[0]]
    if len(info_plists) != 1:
        fail("%s: mac_app_files must name one %s" % (ctx.label, MAC_APP_FILES[0]), attr = "mac_app_files")
    contents = info_plists[0].dirname
    icon_names = {}
    for target, roles in ctx.attr.mac_app_icons.items():
        files = target[DefaultInfo].files.to_list()
        if len(files) != 1:
            fail("%s: the icon %s must be one file" % (ctx.label, target.label), attr = "mac_app_icons")
        inputs.append(files[0])
        for entry in roles.split(","):
            role, _, name = entry.partition(":")
            if role not in ("release", "eap") or not name:
                fail("%s: '%s' is not <release|eap>:<name>" % (ctx.label, entry), attr = "mac_app_icons")
            args.add("--mac-bundle-%s=%s=%s" % ("icon" if role == "release" else "eap-icon", name, files[0].path))
            icon_names["Resources/" + name] = True
    declared = sorted([file.path[len(contents) + 1:] for file in mac_files])
    found = sorted([file.path.rpartition("/Contents/")[2] for file in template] + icon_names.keys())
    if declared != found:
        fail("%s: the macOS app template and icons hold %s, but mac_app_files names %s; update MAC_APP_FILES" % (ctx.label, found, declared))
    args.add_all(template, format_each = "--mac-bundle-template=%s")
    args.add("--mac-bundle-out=" + contents)
    inputs.extend(template)
    outputs.extend(mac_files)

# The templates of the scripts of `bin` and of `Install-Linux-tar.txt`, each with its key: the path below
# `platform/build-scripts/resources`. The tool renders the files of one OS from the templates of that OS.
_SCRIPT_TEMPLATES = [
    "linux/Install-Linux-tar.txt",
    "linux/scripts/executable-template.sh",
    "linux/scripts/format.sh",
    "linux/scripts/inspect.sh",
    "linux/scripts/ltedit.sh",
    "mac/scripts/format.sh",
    "mac/scripts/inspect.sh",
    "mac/scripts/ltedit.sh",
    "win/scripts/executable-template.bat",
    "win/scripts/format.bat",
    "win/scripts/inspect.bat",
    "win/scripts/ltedit.bat",
]

# The directory of the outputs of the home files below the directory of the rule, with one subdirectory per OS token.
HOME_FILES_DIRECTORY = "home"

def home_file_output(name, os, path):
    """The output of the home file `path` of the OS token `os`, for the `home_files` of the `dist_product_files` target `name`."""
    return "%s/%s/%s/%s" % (name, HOME_FILES_DIRECTORY, os, path)

def _home_args(ctx, args, inputs, outputs):
    """Adds the home files of the target OS to the action, and writes the declared files of the other OSes empty.

    A distribution of another OS places none of these files, so no build reads the empty files.
    """
    if not ctx.outputs.home_files:
        if ctx.attr.templates or ctx.attr.home_icons:
            fail("%s: templates and home_icons need home_files" % ctx.label)
        return
    os = ctx.attr.platform.partition("_")[0]
    marker = "/%s/%s/%s/" % (ctx.label.name, HOME_FILES_DIRECTORY, os)
    directory = None
    for file in ctx.outputs.home_files:
        if marker not in file.path:
            ctx.actions.write(file, "")
            continue
        root, _, relative = file.path.partition(marker)
        directory = root + marker[:-1]
        args.add("--home-file=" + relative)
        outputs.append(file)
    if directory == None:
        return
    args.add("--home-files-out=" + directory)
    if ctx.attr.frontend_base_file_name:
        args.add("--frontend-base-file-name=" + ctx.attr.frontend_base_file_name)
    for target, key in (ctx.attr.templates | ctx.attr._script_templates).items():
        files = target[DefaultInfo].files.to_list()
        if len(files) != 1:
            fail("%s: the template %s must be one file" % (ctx.label, target.label), attr = "templates")
        args.add("--template=%s=%s" % (key, files[0].path))
        inputs.append(files[0])
    for target, roles in ctx.attr.home_icons.items():
        files = target[DefaultInfo].files.to_list()
        if len(files) != 1:
            fail("%s: the icon %s must be one file" % (ctx.label, target.label), attr = "home_icons")
        inputs.append(files[0])
        for entry in roles.split(","):
            role, _, path = entry.partition(":")
            if role not in ("release", "eap") or not path:
                fail("%s: '%s' is not <release|eap>:<path>" % (ctx.label, entry), attr = "home_icons")
            args.add("--home-%s=%s=%s" % ("icon" if role == "release" else "eap-icon", path, files[0].path))

def _windows_launcher_args(ctx, args, inputs, outputs):
    """Adds the Windows launchers to the action, or writes the declared launchers empty on another platform.

    A distribution of another OS places no launcher of these outputs, so no build reads the empty files. The icon of the
    launchers of the product is the Windows icon of the home, which `home_icons` names. The launchers of the embedded
    frontend take the application info, the product code and the icon of the frontend.
    """
    launchers = [
        ("windows-gui", ctx.outputs.windows_gui_launcher_out, ctx.file.windows_gui_launcher),
        ("windows-console", ctx.outputs.windows_console_launcher_out, ctx.file.windows_console_launcher),
    ]
    frontend_launchers = [
        ("frontend-windows-gui", ctx.outputs.frontend_windows_gui_launcher_out, ctx.file.frontend_windows_gui_launcher),
        ("frontend-windows-console", ctx.outputs.frontend_windows_console_launcher_out, ctx.file.frontend_windows_console_launcher),
    ]
    if not any([template for _, _, template in launchers + frontend_launchers]):
        for _, out, _ in launchers + frontend_launchers:
            if out:
                ctx.actions.write(out, "")
        return
    for option, out, template in launchers + frontend_launchers:
        if (out == None) != (template == None):
            fail("%s: the template and the output of the %s launcher go together" % (ctx.label, option))
        if template:
            args.add("--%s-launcher=%s" % (option, template.path))
            args.add("--%s-launcher-out=%s" % (option, out.path))
            inputs.append(template)
            outputs.append(out)
    if any([template for _, _, template in frontend_launchers]):
        icons = [ctx.file.frontend_windows_launcher_icon, ctx.file.frontend_windows_launcher_eap_icon]
        if not ctx.file.frontend_application_info or not ctx.attr.frontend_product_code or None in icons:
            fail("%s: a frontend launcher needs frontend_application_info, frontend_product_code and both frontend icons" % ctx.label)
        args.add("--frontend-application-info=" + ctx.file.frontend_application_info.path)
        args.add_all(ctx.attr.frontend_replacements, format_each = "--frontend-replacement=%s")
        args.add("--frontend-product-code=" + ctx.attr.frontend_product_code)
        args.add("--frontend-windows-icon=" + icons[0].path)
        args.add("--frontend-windows-eap-icon=" + icons[1].path)
        inputs.append(ctx.file.frontend_application_info)
        inputs.extend(icons)

def _dist_product_files_impl(ctx):
    outputs = [ctx.outputs.build_txt, ctx.outputs.idea_properties_out, ctx.outputs.vmoptions, ctx.outputs.product_info]
    args = ctx.actions.args()
    args.add("--model=" + ctx.file.model.path)
    args.add("--platform=" + ctx.attr.platform)
    args.add("--application-info=" + ctx.file.application_info.path)
    inputs = [
        ctx.file.model,
        ctx.file.application_info,
        ctx.file.build_number,
        ctx.file.opened_packages,
        ctx.file.idea_properties,
        ctx.file.common_vm_options,
    ]
    if ctx.file.host_application_info:
        args.add("--host-application-info=" + ctx.file.host_application_info.path)
        inputs.append(ctx.file.host_application_info)
    for replacement in ctx.attr.replacements:
        args.add("--replacement=" + replacement)
    args.add("--build-number=" + ctx.file.build_number.path)

    # Without the flags of an installer build, the arguments are the ones of a build before the flags existed.
    args.add("--build-date-seconds=" + (ide_build_date_in_seconds(ctx.attr._build_date) or DIST_PINNED_BUILD_DATE_IN_SECONDS))
    git_revision = ctx.attr._git_revision[BuildSettingInfo].value
    if git_revision and ctx.attr.installer_stamps:
        args.add("--git-revision=" + git_revision)
    if ctx.attr.runtime_module_repository:
        args.add("--runtime-module-repository")
    licenses = [ctx.outputs.third_party_libraries_html, ctx.outputs.third_party_libraries_json]
    if ctx.file.third_party_libraries:
        if None in licenses or not ctx.file.third_party_libraries_catalog:
            fail("%s: third_party_libraries needs third_party_libraries_catalog, third_party_libraries_html and third_party_libraries_json" % ctx.label)
        args.add("--third-party-libraries=" + ctx.file.third_party_libraries.path)
        args.add("--third-party-libraries-catalog=" + ctx.file.third_party_libraries_catalog.path)
        args.add("--third-party-libraries-html-out=" + ctx.outputs.third_party_libraries_html.path)
        args.add("--third-party-libraries-json-out=" + ctx.outputs.third_party_libraries_json.path)
        args.add_all(ctx.files.library_declarations, format_each = "--library-declaration=%s")
        args.add_all(ctx.files.license_entries, format_each = "--license-entries=%s")
        inputs.append(ctx.file.third_party_libraries)
        inputs.append(ctx.file.third_party_libraries_catalog)
        inputs.extend(ctx.files.library_declarations)
        inputs.extend(ctx.files.license_entries)
        outputs.extend(licenses)
    elif licenses != [None, None] or ctx.file.third_party_libraries_catalog or ctx.files.library_declarations or ctx.attr.license_entries:
        fail("%s: third_party_libraries_catalog, third_party_libraries_html, third_party_libraries_json, library_declarations and license_entries need third_party_libraries" % ctx.label)
    if ctx.file.builtin_modules:
        args.add("--builtin-modules=" + ctx.file.builtin_modules.path)
        inputs.append(ctx.file.builtin_modules)
    broken_plugins = []
    lists = ctx.files.broken_plugins
    if len(lists) > 1:
        fail("%s: broken_plugins must give one file or none, got %s" % (ctx.label, lists), attr = "broken_plugins")
    if lists:
        broken_plugins.append(ctx.actions.declare_file(ctx.label.name + "/brokenPlugins.db"))
        args.add("--broken-plugins=" + lists[0].path)
        args.add("--broken-plugins-out=" + broken_plugins[0].path)
        inputs.append(lists[0])
        outputs.extend(broken_plugins)
    plugin_repository_artifacts_url = ctx.attr._plugin_repository_artifacts_url[BuildSettingInfo].value
    if plugin_repository_artifacts_url and ctx.attr.installer_stamps:
        args.add("--plugin-repository-artifacts-url=" + plugin_repository_artifacts_url)
    args.add("--opened-packages=" + ctx.file.opened_packages.path)
    args.add("--idea-properties=" + ctx.file.idea_properties.path)
    args.add("--common-vmoptions=" + ctx.file.common_vm_options.path)
    args.add("--build-txt-out=" + ctx.outputs.build_txt.path)
    args.add("--idea-properties-out=" + ctx.outputs.idea_properties_out.path)
    args.add("--vmoptions-out=" + ctx.outputs.vmoptions.path)
    args.add("--product-info-out=" + ctx.outputs.product_info.path)
    if ctx.outputs.product_info_without_runtime:
        args.add("--product-info-without-runtime-out=" + ctx.outputs.product_info_without_runtime.path)
        outputs.append(ctx.outputs.product_info_without_runtime)
    if ctx.outputs.frontend_vmoptions:
        args.add("--frontend-vmoptions-out=" + ctx.outputs.frontend_vmoptions.path)
        outputs.append(ctx.outputs.frontend_vmoptions)
    if ctx.attr.platform_payload:
        # The names are known at analysis, so the action reads one small file and no jar of the payload.
        core_classpath = ctx.actions.declare_file(ctx.label.name + ".core-classpath.txt")
        ctx.actions.write(
            core_classpath,
            "".join([name + "\n" for name in ctx.attr.platform_payload[DistPlatformPayloadInfo].core_classpath_jar_names]),
        )
        args.add("--core-classpath-jar-names=" + core_classpath.path)
        inputs.append(core_classpath)
    _mac_app_args(ctx, args, inputs, outputs)
    _home_args(ctx, args, inputs, outputs)
    _windows_launcher_args(ctx, args, inputs, outputs)
    ctx.actions.run(
        executable = ctx.executable.tool,
        tools = dist_tool_inputs(ctx.attr.tool),
        arguments = [args],
        inputs = inputs,
        outputs = outputs,
        execution_requirements = installer_stamps_execution_requirements(ctx),
        mnemonic = "DistProductFiles",
        progress_message = "Rendering the launch files of %{label}",
    )
    return [DefaultInfo(files = depset(outputs)), OutputGroupInfo(broken_plugins = depset(broken_plugins))]

dist_product_files = rule(
    doc = """Renders `build.txt`, `bin/idea.properties`, the vmoptions file and `product-info.json` of a product.

    A product with an embedded frontend also gets the vmoptions file of the frontend, so the rule has five outputs.
    With `product_info_without_runtime`, the rule also writes `product-info.json` of the home without the bundled
    runtime. The production writers write that file with no `javaExecutablePath`, and the installer artifacts without a
    runtime take it.
    The outputs have fixed names, because the vmoptions file names depend on the OS and a `select` cannot name an
    output. The component that places them maps each one to its path in the distribution. `product_info_destination`
    and `build_txt_destination` state the paths of `product-info.json` and `build.txt`. The action reads the launch
    model, the application info sources, `build.txt`, `OpenedPackages.txt`, one `idea.properties`, `common.vmoptions`
    and the templates and icons of the home, and nothing else. So it does not read the project model. An installer build
    also passes the build date, the commit hash and the artifacts URL of its TeamCity build as flags. The launch model states no fact of the
    application info and no build number. The action derives them from the declared sources. So an edit of the version,
    the suffix, the release date or the EAP flag changes no generated file. An edit of a common vmoptions line changes
    only `common.vmoptions`.

    A classic-loader launch also reads the core classpath of the platform payload, as a file that the rule writes at
    analysis. The tool renders the `bootClassPathJarNames` of the launch from it, as production does.

    With `builtin_modules`, the action also reads the file of the IDE command `listBundledPlugins`. `product-info.json`
    then states `bundledPlugins`, `modules`, `fileExtensions` and `layout` from it, as production merges them.

    With a file of `broken_plugins`, the action also writes `brokenPlugins.db` for the full build number of `build.txt`, as
    `buildBrokenPlugins` does. The output group `broken_plugins` holds it, and it is empty without the file.

    The rule also writes the home files of the build scripts: the scripts of `bin`, `Install-Linux-tar.txt`, the template
    files of the launch model and the icons of the home. `home_files` declares them for each OS token, and the action
    writes those of the target OS. It takes the release or the EAP variant of each icon by the EAP flag.

    A product with a macOS app also gets `Info.plist`, the `InfoPlist.strings` files of `MAC_APP_FILES` and the icons of
    the app. On macOS the action reads the template and writes them. The year of the copyright line is the year of the
    pinned build date. The action takes the release or the EAP variant of each icon by the EAP flag of the application
    info, so the macOS icons follow the flag too.

    A product with a Windows launcher also gets its GUI launcher, its console launcher, or both. On Windows the action
    patches the launcher of the launcher archive with the names, the version and the Windows icon of the home, as
    `WindowsDistributionBuilder.buildWinLauncher` does. The year of the copyright is the year of the build date.
    A language server has no icon of the home, and its launchers keep the icon of the archive. A product with an embedded
    frontend also gets the launchers of the frontend, as `copyFilesForOsDistribution` writes them with the build context
    of the frontend.
    """,
    implementation = _dist_product_files_impl,
    attrs = {
        "tool": attr.label(
            default = Label("//platform/build-scripts/bazel-rules:product_files"),
            executable = True,
            cfg = "exec",
        ),
        "model": attr.label(allow_single_file = [".json"], mandatory = True, doc = "The launch model that the plan generator writes for the product."),
        "platform": attr.string(mandatory = True, doc = "The `HOST_PLATFORMS` entry to render for, such as `darwin_aarch64`."),
        "application_info": attr.label(
            allow_single_file = [".xml"],
            mandatory = True,
            doc = "The `idea/<prefix>ApplicationInfo.xml` source of the product, before the marker replacement.",
        ),
        "host_application_info": attr.label(
            allow_single_file = [".xml"],
            doc = "The application info source of the host product of a frontend. The host states the names, the version and the release date.",
        ),
        "replacements": attr.string_list(doc = "`ProductProperties.appInfoXmlReplacements` as `KEY=VALUE`, in their order."),
        "build_number": attr.label(
            allow_single_file = True,
            default = Label("@community//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_build_number_file"),
            doc = "The file whose text is the build number of the distribution.",
        ),
        "opened_packages": attr.label(
            allow_single_file = True,
            default = Label("//platform/platform-impl:resources/META-INF/OpenedPackages.txt"),
        ),
        "installer_stamps": attr.bool(
            default = True,
            doc = "Whether the files state `ide_git_revision` and `ide_plugin_repository_artifacts_url`. The files of a home " +
                  "that an IDE run of the installer build starts leave them out: each build gives them new values, so the " +
                  "run would get a new key in each build. The installer export takes the stamped files.",
        ),
        "_build_date": IDE_BUILD_DATE_ATTR,
        "_git_revision": attr.label(
            default = Label("//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_git_revision"),
            providers = [BuildSettingInfo],
        ),
        "_plugin_repository_artifacts_url": attr.label(
            default = Label("//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_plugin_repository_artifacts_url"),
            providers = [BuildSettingInfo],
        ),
        "idea_properties": attr.label(allow_single_file = True, mandatory = True, doc = "The base `idea.properties` that the model names."),
        "common_vm_options": attr.label(
            allow_single_file = True,
            default = Label("@community//bin:common.vmoptions"),
            doc = "The vmoptions lines of every product, between the memory lines and the product lines of the model.",
        ),
        "build_txt": attr.output(mandatory = True),
        "idea_properties_out": attr.output(mandatory = True),
        "vmoptions": attr.output(mandatory = True),
        "product_info": attr.output(mandatory = True),
        "product_info_without_runtime": attr.output(
            doc = "`product-info.json` of the home without the bundled runtime: the launch has no `javaExecutablePath`. " +
                  "The installer artifacts without a runtime take it.",
        ),
        "third_party_libraries": attr.label(
            allow_single_file = [".json"],
            doc = "The table of the third-party libraries that the plan generator writes for an installer product: the keys " +
                  "of its entries in `third_party_libraries_catalog`. The tool writes `license/third-party-libraries.json` " +
                  "and `license/third-party-libraries.html` from it.",
        ),
        "third_party_libraries_catalog": attr.label(
            allow_single_file = [".json"],
            doc = "The entries of the tables of all installer products, each one once, by key. Set it with `third_party_libraries`.",
        ),
        "library_declarations": attr.label_list(
            allow_files = [".iml", ".xml"],
            doc = "The `.iml` files and the project library files that declare the libraries that the table names in place " +
                  "of a version. The tool reads the version of each such library from its declaration.",
        ),
        "license_entries": attr.label_list(
            allow_files = [".json"],
            doc = "The license entries that a prepared layout asset source writes, such as the npm packages of the Jupyter " +
                  "frontend. The tool adds them to the table, as the build scripts add them to `allLibraryLicenses`. A " +
                  "target without a file adds nothing.",
        ),
        "builtin_modules": attr.label(
            allow_single_file = [".json"],
            doc = "The file that the IDE command `listBundledPlugins` writes. The tool writes its plugins, plugin aliases, " +
                  "file extensions and layout into `product-info.json`.",
        ),
        "broken_plugins": attr.label(
            allow_files = True,
            doc = "The Marketplace list `brokenPlugins.json`, or a filegroup without a file. `@broken_plugins//:list` gives " +
                  "the list that a CI build provides.",
        ),
        "third_party_libraries_html": attr.output(doc = "`license/third-party-libraries.html`. Set it with `third_party_libraries`."),
        "third_party_libraries_json": attr.output(doc = "`license/third-party-libraries.json`. Set it with `third_party_libraries`."),
        "frontend_vmoptions": attr.output(
            doc = "The vmoptions file of the embedded frontend. Set it when the launch model states `frontendVmOptions`, and only then.",
        ),
        "mac_app_files": attr.output_list(
            doc = "The files of `MAC_APP_FILES` and `Resources/<icon>` for each icon, below one `Contents` directory, in any order. " +
                  "Set them for a product with a macOS app.",
        ),
        "mac_app_icons": attr.label_keyed_string_dict(
            allow_files = True,
            doc = "The icons of the macOS app, with the value of `mac_app_icon_roles`. Set it on macOS for a product with `mac_app_files`.",
        ),
        "mac_app_template": attr.label(
            allow_files = True,
            doc = "The macOS app template, `//platform/build-scripts:mac_app_template`. Set it on macOS for a product with `mac_app_files`.",
        ),
        "home_files": attr.output_list(
            doc = "The text files and the icons of the home that the tool writes, each at `home_file_output` of its OS token " +
                  "and its home path. The action writes those of the target OS, and the rule writes the others empty.",
        ),
        "frontend_base_file_name": attr.string(
            doc = "The base file name of the embedded frontend, from the plan of the frontend. The Linux home then has the " +
                  "launcher script `bin/<name>.sh` of the frontend, which `home_files` must name.",
        ),
        "templates": attr.label_keyed_string_dict(
            allow_files = True,
            doc = "The template files of the launch model, each with its `template` key.",
        ),
        "home_icons": attr.label_keyed_string_dict(
            allow_files = True,
            doc = "The icons of the home of the target OS, each with its roles, as `<release|eap>:<home path>,...`.",
        ),
        "_script_templates": attr.label_keyed_string_dict(
            allow_files = True,
            default = {"//platform/build-scripts:resources/" + key: key for key in _SCRIPT_TEMPLATES},
        ),
        "runtime_module_repository": attr.bool(
            doc = "The distribution composes the runtime module repository, so the launch names `modules/module-descriptors.dat`. " +
                  "A platform set of an installer platform sets it.",
        ),
        "windows_gui_launcher": attr.label(
            allow_single_file = [".exe"],
            doc = "The GUI launcher of the launcher archive. Set it on Windows for a product with `windows_gui_launcher_out`.",
        ),
        "windows_gui_launcher_out": attr.output(doc = "The patched GUI launcher, `bin/<base>64.exe`, or `bin/<base>.exe` for a language server."),
        "windows_console_launcher": attr.label(
            allow_single_file = [".exe"],
            doc = "The console launcher of the launcher archive. Set it on Windows for a product with `windows_console_launcher_out`.",
        ),
        "windows_console_launcher_out": attr.output(doc = "The patched console launcher, `bin/<base>.exe`."),
        "frontend_windows_gui_launcher": attr.label(
            allow_single_file = [".exe"],
            doc = "The GUI launcher of the launcher archive for the embedded frontend. Set it on Windows with `frontend_windows_gui_launcher_out`.",
        ),
        "frontend_windows_gui_launcher_out": attr.output(doc = "The patched GUI launcher of the embedded frontend, `bin/<frontend base>64.exe`."),
        "frontend_windows_console_launcher": attr.label(
            allow_single_file = [".exe"],
            doc = "The console launcher of the launcher archive for the embedded frontend. Set it on Windows with `frontend_windows_console_launcher_out`.",
        ),
        "frontend_windows_console_launcher_out": attr.output(doc = "The patched console launcher of the embedded frontend, `bin/<frontend base>.exe`."),
        "frontend_application_info": attr.label(
            allow_single_file = [".xml"],
            doc = "The application info source of the embedded frontend. The application info of the product is its host.",
        ),
        "frontend_replacements": attr.string_list(doc = "`ProductProperties.appInfoXmlReplacements` of the embedded frontend as `KEY=VALUE`."),
        "frontend_product_code": attr.string(doc = "The product code of the embedded frontend, such as `JBC`."),
        "frontend_windows_launcher_icon": attr.label(
            allow_single_file = [".ico"],
            doc = "The icon of the launchers of the embedded frontend in a release build.",
        ),
        "frontend_windows_launcher_eap_icon": attr.label(
            allow_single_file = [".ico"],
            doc = "The icon of the launchers of the embedded frontend in an EAP build.",
        ),
        "platform_payload": attr.label(
            providers = [DistPlatformPayloadInfo],
            doc = "The platform payload of the distribution, for its core classpath. Set it for a classic-loader launch, and only then. " +
                  "A modular-loader launch states `platform-loader.jar` in the launch model.",
        ),
    } | INSTALLER_STAMPS_ATTRS,
)

def _dist_launch_model_impl(ctx):
    out = ctx.actions.declare_file(ctx.attr.out)
    ctx.actions.write(output = out, content = ctx.attr.content)
    return [DefaultInfo(files = depset([out]), runfiles = ctx.runfiles(files = [out]))]

dist_launch_model = rule(
    implementation = _dist_launch_model_impl,
    doc = "Writes a product launch model JSON file synthesized from `DIST_PLANS[product].launch.model`.",
    attrs = {
        "out": attr.string(mandatory = True),
        "content": attr.string(mandatory = True),
    },
)

dist_third_party_libraries_table = rule(
    implementation = _dist_launch_model_impl,
    doc = "Writes a product third-party libraries key table JSON file synthesized from `DIST_PLANS[product].third_party_library_keys`.",
    attrs = {
        "out": attr.string(mandatory = True),
        "content": attr.string(mandatory = True),
    },
)
