"""Checks which actions `ide_mac_sit` declares for the flags of an installer build."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts")
load("//platform/build-scripts/bazel-rules:native_files_signing.bzl", "native_files_signing")
load(":ide_mac_archive_rules.bzl", "ide_mac_sit")

_RULES = "//platform/build-scripts/bazel-rules:"

# `config_settings` takes a fixed label, so the suite declares the target under this name.
_SIGNING_FIXTURE = "ide_mac_archive_test_signing"

def _mac_sit_test_impl(ctx):
    env = analysistest.begin(ctx)
    actions = {action.mnemonic: action for action in analysistest.target_actions(env) if action.mnemonic.startswith("DistMac")}
    asserts.equals(env, ctx.attr.mnemonics, sorted(actions), "actions")
    for mnemonic, expected in ctx.attr.arguments.items():
        argv = actions[mnemonic].argv
        for argument in expected:
            asserts.true(env, argument in argv, "%s has no argument %s: %s" % (mnemonic, argument, argv))

    # The accounts are in files that the tools read, so a new secret reruns nothing, and no log states one.
    for action in actions.values():
        paths = [file.path for file in action.inputs.to_list()]
        asserts.false(env, "/agent/sign" in paths or "/agent/notary" in paths, "The credentials must not be inputs.")
    return analysistest.end(env)

def _mac_sit_test(signing = True, notarize = True, skip_steps = []):
    return analysistest.make(
        _mac_sit_test_impl,
        attrs = {
            "arguments": attr.string_list_dict(),
            "mnemonics": attr.string_list(),
        },
        config_settings = {
            str(Label("//build:installer_mac_notarize")): notarize,
            str(Label("//build:installer_skip_steps")): skip_steps,
            str(Label(_RULES + "native_files_signing")): str(Label("//build:" + _SIGNING_FIXTURE if signing else _RULES + "native_files_signing_off")),
            str(Label(_RULES + "native_files_signing_credentials")): "/agent/sign",
            str(Label(_RULES + "notary_credentials")): "/agent/notary",
        },
    )

_notarized_test = _mac_sit_test()
_not_notarized_test = _mac_sit_test(notarize = False)
_notarization_step_test = _mac_sit_test(skip_steps = ["mac_notarize"])
_zip_only_test = _mac_sit_test(skip_steps = ["mac_dmg", "mac_sit"])
_dmg_only_test = _mac_sit_test(skip_steps = ["mac_sit"])
_sign_step_test = _mac_sit_test(skip_steps = ["mac_sign"])
_unsigned_test = _mac_sit_test(signing = False)

def ide_mac_archive_test_suite(name):
    """Registers the tests of `ide_mac_sit`."""
    native.genrule(
        name = name + "_zip",
        outs = [name + ".mac.zip"],
        cmd = "touch $@",
        tags = ["manual"],
    )
    native_files_signing(
        name = _SIGNING_FIXTURE,
        client = name + "_zip",
        client_version = "1",
        mac_certificate = "00",
        mac_certificate_property = "mac",
        mac_identity = "Test Identity",
        tags = ["manual"],
        windows_certificate = "00",
        windows_certificate_property = "windows",
    )
    ide_mac_sit(name = name + "_sit", mac_zip = name + "_zip", tags = ["manual"])
    for suffix, test, mnemonics in [
        ("_notarized", _notarized_test, ["DistMacArchiveSign", "DistMacNotarySubmit"]),
        ("_not_notarized", _not_notarized_test, ["DistMacArchiveSign"]),
        ("_notarization_step", _notarization_step_test, ["DistMacArchiveSign"]),
        ("_zip_only", _zip_only_test, []),
        ("_dmg_only", _dmg_only_test, ["DistMacArchiveSign", "DistMacNotarySubmit"]),
        ("_sign_step", _sign_step_test, []),
        ("_unsigned", _unsigned_test, []),
    ]:
        arguments = {
            "DistMacArchiveSign": [
                "--credentials=/agent/sign",
                "--content-type=application/x-mac-app-zip",
                "--extension=mac_codesign_options=runtime",
                "--extension=mac_codesign_identity=Test Identity",
                "--extension=mac_codesign_force=true",
            ],
            "DistMacNotarySubmit": ["submit", "--credentials=/agent/notary"],
        }
        test(
            name = name + suffix,
            size = "small",
            arguments = {mnemonic: arguments[mnemonic] for mnemonic in mnemonics},
            mnemonics = mnemonics,
            target_under_test = ":%s_sit" % name,
        )
    native.test_suite(
        name = name,
        tests = [
            name + suffix
            for suffix in ["_notarized", "_not_notarized", "_notarization_step", "_zip_only", "_dmg_only", "_sign_step", "_unsigned"]
        ],
    )
