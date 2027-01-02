"""Checks the actions of `ide_published_file_rules.bzl` and the published name of an installer."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts")
load("//platform/build-scripts/bazel-rules:native_files_signing.bzl", "native_files_signing")
load(":ide_installer_declarations.bzl", "installer_base_name")
load(":ide_published_file_rules.bzl", "DMG_SBOM_ATTRS", "PUBLISHED_FILE_ATTRS", "dmg_sbom", "published_file", "published_file_outputs", "sbom_inputs")

_RULES = "//platform/build-scripts/bazel-rules:"
_SIGNING_FIXTURE = "ide_published_file_test_signing"

# Any source file: the tests read only the declared actions.
_FILE = "ide_published_file_rules.bzl"

def _published_file_fixture_impl(ctx):
    file = ctx.file.file
    inputs = sbom_inputs(content = file, jar_checksums = file, library_metadata = file, runtime_checksums = file)
    published = published_file(ctx, file, "linux", ctx.attr.name_end, inputs, with_runtime = ctx.attr.with_runtime)
    dmg = dmg_sbom(ctx, "mac", inputs, with_runtime = ctx.attr.with_runtime)
    return [DefaultInfo(files = depset(published_file_outputs(published) + ([dmg] if dmg else [])))]

_published_file_fixture = rule(
    implementation = _published_file_fixture_impl,
    attrs = {
        "file": attr.label(allow_single_file = True, mandatory = True),
        "name_end": attr.string(mandatory = True),
        "with_runtime": attr.bool(default = True),
    } | PUBLISHED_FILE_ATTRS | DMG_SBOM_ATTRS,
)

def _published_file_test_impl(ctx):
    env = analysistest.begin(ctx)
    actions = {action.mnemonic: action for action in analysistest.target_actions(env)}
    asserts.equals(env, ctx.attr.mnemonics, sorted([mnemonic for mnemonic in actions if mnemonic.startswith("Dist")]), "actions")
    checksums = actions["DistArtifactChecksums"].argv
    asserts.true(env, "--name=" + ctx.attr.published_name in checksums, "The name must be %s: %s" % (ctx.attr.published_name, checksums))
    if "DistChecksumSign" in actions:
        # The two signatures have one mnemonic, and the map keeps the last one.
        argv = actions["DistChecksumSign"].argv
        for argument in ["--credentials=/agent/sign", "--content-type=application/x-binary", "--extension=gpg-key-identity=B46D"]:
            asserts.true(env, argument in argv, "DistChecksumSign has no argument %s: %s" % (argument, argv))
        signatures = [
            file.basename.removeprefix(ctx.attr.target_name)
            for action in analysistest.target_actions(env)
            if action.mnemonic == "DistChecksumSign"
            for file in action.outputs.to_list()
        ]
        asserts.equals(env, [".linux.sha256.asc", ".linux.sha512.asc"], signatures, "signatures")
    if "DistSbom" in actions:
        argv = actions["DistSbom"].argv
        inputs = [file.basename for file in actions["DistSbom"].inputs.to_list()]
        asserts.true(env, ctx.attr.target_name + ".linux.checksums.json" in inputs, "The checksums of the installer must be an input: %s" % inputs)
        asserts.false(env, [argument for argument in argv if argument.startswith("--artifact=")], "The action must not read the installer again.")
        for argument in ["--download-url=https://example.com/ide", "--namespace=https://example.com/ide", "--product-code=TI"]:
            asserts.true(env, argument in argv, "DistSbom has no argument %s: %s" % (argument, argv))
        asserts.equals(
            env,
            ctx.attr.with_runtime,
            bool([argument for argument in argv if argument.startswith("--runtime-checksums=")]),
            "the runtime in the software bill of materials",
        )
    if "DistDmgSbomInputs" in actions:
        # The agent runs the tool in the directory, so a path in the options must be the name of a file of the directory.
        names = [argument.split("=")[1] for argument in actions["DistDmgSbomInputs"].argv if argument.startswith("--file=")]
        for name in ["options", "sbom-arm64", "sbom-x86_64"]:
            asserts.true(env, name in names, "The directory has no %s: %s" % (name, names))
        options = dict([line.split("=", 1) for line in actions["FileWrite"].content.splitlines()])
        for option, name in {"--content": "content.bzl", "--eula": "eula.html", "--jar-checksums": "jar-checksums.bzl"}.items():
            asserts.equals(env, name, options[option], option)
            asserts.true(env, name in names, "The directory has no %s: %s" % (name, names))
    return analysistest.end(env)

def _make_published_file_test(skip_steps = [], signing = False):
    return analysistest.make(
        _published_file_test_impl,
        attrs = {
            "mnemonics": attr.string_list(mandatory = True),
            "published_name": attr.string(mandatory = True),
            "target_name": attr.string(mandatory = True),
            "with_runtime": attr.bool(default = True),
        },
        config_settings = {
            str(Label("//build:installer_skip_steps")): skip_steps,
            str(Label(_RULES + "native_files_signing")): str(Label("//build:" + _SIGNING_FIXTURE if signing else _RULES + "native_files_signing_off")),
            str(Label(_RULES + "native_files_signing_credentials")): "/agent/sign",
        },
    )

_published_file_test = _make_published_file_test()
_sbom_step_test = _make_published_file_test(skip_steps = ["sbom"])
_dmg_step_test = _make_published_file_test(skip_steps = ["mac_dmg"])
_signed_test = _make_published_file_test(signing = True)
_checksum_sign_step_test = _make_published_file_test(signing = True, skip_steps = ["checksum_sign"])

def _base_name_fixture_impl(ctx):
    file = ctx.actions.declare_file(ctx.label.name)
    ctx.actions.write(file, ctx.attr.base_name)
    return [DefaultInfo(files = depset([file]))]

_base_name_fixture = rule(
    implementation = _base_name_fixture_impl,
    attrs = {"base_name": attr.string(mandatory = True)},
)

def _base_name_test_impl(ctx):
    env = analysistest.begin(ctx)
    asserts.equals(env, ctx.attr.expected, analysistest.target_actions(env)[0].content, "base name")
    return analysistest.end(env)

def _make_base_name_test(checked, eap):
    return analysistest.make(
        _base_name_test_impl,
        attrs = {"expected": attr.string(mandatory = True)},
        config_settings = {
            str(Label("//build:installer_checked")): checked,
            str(Label("//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_eap")): eap,
        },
    )

_eap_test = _make_base_name_test(checked = True, eap = "true")
_rc_test = _make_base_name_test(checked = False, eap = "true")
_checked_release_test = _make_base_name_test(checked = True, eap = "false")
_release_test = _make_base_name_test(checked = False, eap = "false")

def ide_published_file_test_suite(name):
    """Registers the tests of `ide_published_file_rules.bzl`."""
    native_files_signing(
        name = _SIGNING_FIXTURE,
        client = _FILE,
        client_version = "1",
        gpg_key_identity = "B46D",
        mac_certificate = "00",
        mac_certificate_property = "mac",
        mac_identity = "Test Identity",
        tags = ["manual"],
        windows_certificate = "00",
        windows_certificate_property = "windows",
    )
    tests = []
    all_actions = ["DistArtifactChecksums", "DistDmgSbomInputs", "DistSbom"]
    for suffix, test, mnemonics, attributes in [
        ("_all", _published_file_test, all_actions, {}),
        ("_whole_name", _published_file_test, all_actions, {"name_end": "ide_@SNAP_VERSION@_amd64.snap"}),
        ("_without_runtime", _published_file_test, all_actions, {"with_runtime": False}),
        ("_without_download_url", _published_file_test, ["DistArtifactChecksums"], {"download_url": None}),
        ("_without_sbom_step", _sbom_step_test, ["DistArtifactChecksums"], {}),
        ("_signed", _signed_test, sorted(all_actions + ["DistChecksumSign"]), {}),
        ("_without_checksum_sign_step", _checksum_sign_step_test, all_actions, {}),
        ("_without_dmg_step", _dmg_step_test, ["DistArtifactChecksums", "DistSbom"], {}),
    ]:
        fixture = name + suffix + "_fixture"
        attributes = {
            "download_url": "https://example.com/ide",
            "name_end": "-aarch64.tar.gz",
        } | attributes
        _published_file_fixture(
            name = fixture,
            application_info = _FILE,
            base_name = "ide-@BUILD_NUMBER@",
            file = _FILE,
            product_code = "TI",
            tags = ["manual"],
            **attributes
        )
        test(
            name = name + suffix,
            size = "small",
            mnemonics = mnemonics,
            published_name = attributes["name_end"] if "@" in attributes["name_end"] else "ide-@BUILD_NUMBER@" + attributes["name_end"],
            target_name = fixture,
            target_under_test = fixture,
            with_runtime = attributes.get("with_runtime", True),
        )
        tests.append(name + suffix)

    # The names of Rider: only an EAP has the build number, and only a build with assertions has the suffix.
    names = struct(base_name = "ide-@VERSION@-@BUILD_NUMBER@", checked_name_suffix = ".Checked", release_base_name = "ide-@VERSION@")
    _base_name_fixture(name = name + "_base_name", base_name = installer_base_name(names), tags = ["manual"])
    for suffix, test, expected in [
        ("_eap", _eap_test, "ide-@VERSION@-@BUILD_NUMBER@.Checked"),
        ("_rc", _rc_test, "ide-@VERSION@-@BUILD_NUMBER@"),
        ("_checked_release", _checked_release_test, "ide-@VERSION@.Checked"),
        ("_release", _release_test, "ide-@VERSION@"),
    ]:
        test(name = name + suffix, size = "small", expected = expected, target_under_test = name + "_base_name")
        tests.append(name + suffix)
    native.test_suite(name = name, tests = tests)
