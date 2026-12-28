"""The license of a third-party library: the rule that a person writes, and the set that `library_metadata` reads.

A `library_license` names its libraries by strings, not by dependencies. A dependency would make Bazel download the jars
of every library of the repository for each product. A test compares the strings with the libraries of the project, so
the name of a missing library fails there.
"""

# The license names of the SPDX identifiers that most of the libraries have. A `library_license` with such an identifier
# states `license` only to show another name.
_LICENSE_NAMES = {
    "0BSD": "BSD Zero Clause",
    "Apache-2.0": "Apache 2.0",
    "BSD-2-Clause": "BSD 2-Clause",
    "BSD-3-Clause": "BSD 3-Clause",
    "CC0-1.0": "Public Domain (CC0)",
    "CDDL-1.1": "CDDL 1.1",
    "EPL-1.0": "EPL 1.0",
    "EPL-2.0": "EPL 2.0",
    "GPL-2.0 WITH Classpath-exception-2.0": "GPL 2.0 + Classpath",
    "LGPL-2.0-only": "LGPL 2.0",
    "LGPL-2.1-only": "LGPL 2.1",
    "LGPL-2.1-or-later": "LGPL 2.1+",
    "LGPL-3.0-only": "LGPL 3.0",
    "MIT": "MIT",
    "MPL-2.0": "MPL 2.0",
    "UPL-1.0": "UPL 1.0",
    "Unlicense": "The Unlicense",
}

# The license of a library of JetBrains. `third-party-libraries.*` leaves such a library out.
JETBRAINS_LICENSE = "JetBrains"

_UPSTREAM_KEYS = [
    "group_id",
    "artifact_id",
    "version",
    "revision",
    "maven_repository_url",
    "source_code_url",
    "supplier",
]

LibraryLicenseInfo = provider(
    doc = "One `library_license`. An absent value is `None`, and a label is in its canonical form.",
    fields = {
        "target": "string: the label of the `library_license` target, for a failure.",
        "name": "string: the presentable name of the library.",
        "libraries": "tuple of string: the labels of the libraries that `maven_artifacts` does not name.",
        "maven_artifacts": "tuple of string: the `group:artifact` or `group:*` of the libraries.",
        "attached_to": "string: the label of the module that holds the library in its sources or resources.",
        "products": "tuple of string: the products that `attached_to` counts for, or empty for every product.",
        "transitive": "bool: whether the entry describes a library inside the jars of the libraries that it names.",
        "url": "string: the site of the library.",
        "version": "string: the version, for a library whose Maven coordinates do not give it.",
        "license": "string: the name of the license.",
        "license_url": "string: the page with the license text.",
        "spdx_identifier": "string: the SPDX license expression.",
        "supplier": "string: the SPDX package supplier.",
        "copyright_text": "string: the SPDX copyright text.",
        "forked_from": "dict of string to string: the origin of a fork, with the keys of the attribute.",
    },
)

LibraryLicensesInfo = provider(
    doc = "The `library_license` targets of one repository half and of the halves below it.",
    fields = {"licenses": "depset of LibraryLicenseInfo."},
)

def _supplier(value):
    if value and not value.startswith("Organization: ") and not value.startswith("Person: "):
        fail("the supplier '%s' must start with 'Organization: ' or 'Person: '" % value, attr = "supplier")
    return value or None

def _forked_from(value):
    if not value:
        return None
    unknown = [key for key in value if key not in _UPSTREAM_KEYS]
    if unknown:
        fail("unknown keys %s, expected some of %s" % (unknown, _UPSTREAM_KEYS), attr = "forked_from")
    if "group_id" not in value or "artifact_id" not in value:
        fail("a fork states `group_id` and `artifact_id`", attr = "forked_from")
    if ("version" in value) != ("maven_repository_url" in value):
        fail("`version` and `maven_repository_url` go together", attr = "forked_from")
    if "revision" in value and ("version" in value or "source_code_url" not in value):
        fail("`revision` needs `source_code_url` and excludes `version`", attr = "forked_from")
    _supplier(value.get("supplier"))
    return value

def _library_license_impl(ctx):
    libraries = [str(ctx.package_relative_label(label)) for label in ctx.attr.libraries]
    for artifact in ctx.attr.maven_artifacts:
        if len(artifact.split(":")) != 2:
            fail("'%s' is not <group>:<artifact> or <group>:*" % artifact, attr = "maven_artifacts")
    has_library = libraries or ctx.attr.maven_artifacts
    if not has_library and not ctx.attr.attached_to:
        fail("state the Maven artifacts, the libraries or the module that holds the library", attr = "maven_artifacts")
    if ctx.attr.products and not ctx.attr.attached_to:
        fail("only an entry with attached_to can name the products", attr = "products")
    license = ctx.attr.license or _LICENSE_NAMES.get(ctx.attr.spdx_identifier)
    if not license:
        fail("state the license: the SPDX identifier '%s' has no known name" % ctx.attr.spdx_identifier, attr = "license")
    if license == JETBRAINS_LICENSE:
        if ctx.attr.license_url or ctx.attr.spdx_identifier:
            fail("a library of JetBrains has no license_url and no spdx_identifier", attr = "license")
    elif not ctx.attr.display_name or not ctx.attr.url:
        fail("a third-party library needs display_name and url", attr = "display_name")
    if ctx.attr.transitive and not has_library:
        fail("a transitive library needs the libraries whose jars hold it", attr = "transitive")
    return [LibraryLicenseInfo(
        target = str(ctx.label),
        name = ctx.attr.display_name or ctx.label.name,
        libraries = tuple(libraries),
        maven_artifacts = tuple(ctx.attr.maven_artifacts),
        attached_to = str(ctx.package_relative_label(ctx.attr.attached_to)) if ctx.attr.attached_to else None,
        products = tuple(ctx.attr.products),
        transitive = ctx.attr.transitive,
        url = ctx.attr.url or None,
        version = ctx.attr.version or None,
        license = license,
        license_url = ctx.attr.license_url or None,
        spdx_identifier = ctx.attr.spdx_identifier or None,
        supplier = _supplier(ctx.attr.supplier),
        copyright_text = ctx.attr.copyright_text or None,
        forked_from = _forked_from(ctx.attr.forked_from),
    )]

library_license = rule(
    doc = """The license of a library that a distribution holds.

`library_metadata` finds the entry by the Maven artifact or the label of the library, or by the label of the module that
`attached_to` names.
The Maven coordinates, the version and the SHA-256 of the library come from its `http_file`, so the entry does not state
them.""",
    implementation = _library_license_impl,
    attrs = {
        "display_name": attr.string(doc = "The presentable name of the library."),
        "libraries": attr.string_list(
            doc = "The labels of the library targets, as the module that uses the library names them in `deps`. State a label " +
                  "only for a library without Maven coordinates, or when two entries describe libraries with one artifact. A " +
                  "label wins over an artifact of another entry.",
        ),
        "maven_artifacts": attr.string_list(
            doc = "The `group:artifact` of the libraries. The artifact of a library is its first jar. Two libraries with one " +
                  "license, such as two artifacts of one project, can share the entry. The version is the version of the first " +
                  "one that the product has. `group:*` stands for every artifact of the group that no entry names.",
        ),
        "attached_to": attr.string(
            doc = "The label of a module that holds the library in its sources, its resources or a directory of its plugin. Set it " +
                  "for a library without a target.",
        ),
        "products": attr.string_list(
            doc = "The products, as the distribution plan names them, that ship the files of an `attached_to` entry. Set it for " +
                  "a tool that a product places beside a module, when another product has the module without the tool.",
        ),
        "transitive": attr.bool(
            doc = "Whether the entry describes another library inside the jars of the libraries that it names. The entry of " +
                  "the library itself does not set it.",
        ),
        "url": attr.string(doc = "The site of the library."),
        "version": attr.string(
            doc = "The version of a library without Maven coordinates or of a transitive one. `custom revision` stands for a " +
                  "library that is built from a revision without a version.",
        ),
        "license": attr.string(doc = "The name of the license. The default is the name of a common `spdx_identifier`."),
        "license_url": attr.string(doc = "The page with the text of the license."),
        "spdx_identifier": attr.string(doc = "The expression of the SPDX license list, https://spdx.org/licenses/."),
        "supplier": attr.string(
            doc = "The supplier, `Organization: <name>` or `Person: <name>`, see " +
                  "https://spdx.github.io/spdx-spec/v2.3/package-information/#75-package-supplier-field.",
        ),
        "copyright_text": attr.string(
            doc = "The copyright text, see https://spdx.github.io/spdx-spec/v2.3/package-information/#717-copyright-text-field.",
        ),
        "forked_from": attr.string_dict(
            doc = "The library that this one is a fork of: `group_id` and `artifact_id`, then `version` with " +
                  "`maven_repository_url` for a published library, or `revision` with `source_code_url`, and the `supplier`.",
        ),
    },
)

def license_fields(license):
    """The fields of a `LibraryLicenseInfo` as a dict for JSON, without its libraries and its version."""
    fork = license.forked_from
    return {
        "name": license.name,
        "url": license.url,
        "license": license.license,
        "licenseUrl": license.license_url,
        "spdxIdentifier": license.spdx_identifier,
        "supplier": license.supplier,
        "copyrightText": license.copyright_text,
        "attachedTo": license.attached_to,
        "products": license.products,
        "transitive": license.transitive,
        "forkedFrom": {
            "groupId": fork["group_id"],
            "artifactId": fork["artifact_id"],
            "version": fork.get("version"),
            "revision": fork.get("revision"),
            "mavenRepositoryUrl": fork.get("maven_repository_url"),
            "sourceCodeUrl": fork.get("source_code_url"),
            "supplier": fork.get("supplier"),
        } if fork else None,
    }

def _library_license_set_impl(ctx):
    licenses = depset(
        [target[LibraryLicenseInfo] for target in ctx.attr.licenses],
        transitive = [target[LibraryLicensesInfo].licenses for target in ctx.attr.deps],
    )
    out = ctx.actions.declare_file(ctx.label.name + ".json")
    ctx.actions.write(out, json.encode_indent([
        {"target": license.target, "libraries": license.libraries, "mavenArtifacts": license.maven_artifacts, "version": license.version} | license_fields(license)
        for license in licenses.to_list()
    ], indent = "  ") + "\n")
    return [DefaultInfo(files = depset([out])), LibraryLicensesInfo(licenses = licenses)]

_library_license_set = rule(
    doc = "The union of `library_license` targets. The default output is a JSON file of every entry, for a test.",
    implementation = _library_license_set_impl,
    attrs = {
        "licenses": attr.label_list(providers = [LibraryLicenseInfo]),
        "deps": attr.label_list(providers = [LibraryLicensesInfo]),
    },
)

def library_license_set(name, deps = [], visibility = None):
    """Declares the set of every `library_license` that the package declares above the call.

    Args:
        name: The name of the target.
        deps: The sets of other packages.
        visibility: The visibility of the target.
    """
    _library_license_set(
        name = name,
        licenses = sorted([":" + rule_name for rule_name, rule in native.existing_rules().items() if rule["kind"] == "library_license"]),
        deps = deps,
        visibility = visibility,
    )
