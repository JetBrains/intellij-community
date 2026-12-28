"""The Maven data and the licenses of the libraries of one product, joined at build time.

`library_metadata` takes the content of a product and finds the `library_license` of each library by its Maven
artifact or by its label. Its output `<name>.json` has two lists:

* `libraries`: each library of the product with its `label` and its `jars`. A jar has `file`, and a jar from a Maven
  repository also has `coordinates`, `sha256` and `url`.
* `licenses`: each license entry of the product, sorted by name, with the fields of `library_license`, the `version` and
  the `libraries` that it covers in this product.
"""

load(":dist_content.bzl", "DistContentInfo")
load(":library_license.bzl", "LibraryLicensesInfo", "license_fields")

# The Maven groups of JetBrains. A library of such a group needs no `library_license`.
_JETBRAINS_GROUPS = ("org.jetbrains", "com.jetbrains", "com.intellij", "ai.grazie", "io.ktor")

def _library_jars(entry):
    """The jars of one library of the content, in merge order, each with its Maven data if it has any."""
    maven_by_file = {}
    for jar in entry.maven:
        file = jar.url.rpartition("/")[2]
        if maven_by_file.setdefault(file, jar) != jar:
            fail("the library %s has two Maven jars with the file name %s" % (entry.label, file))
    result = []
    for file in entry.jars:
        maven = maven_by_file.get(file.basename)
        result.append({"file": file.basename} | ({
            "coordinates": maven.coordinates,
            "sha256": maven.sha256,
            "url": maven.url,
        } if maven else {}))
    return result

def _coordinates(jars):
    """`[group, artifact, version]` of a library: the coordinates of its first jar, which is the artifact itself."""
    return jars[0]["coordinates"].split(":") if "coordinates" in jars[0] else None

def join_library_metadata(product, libraries, modules, licenses):
    """Joins the content of a product with the license entries.

    Args:
        product: The name of the product, as `products` of a license names it.
        libraries: The jars of each library of the product by its label, as `_library_jars` gives them.
        modules: The labels of the modules of the product, as the keys of a dict.
        licenses: The `LibraryLicenseInfo` list of every license entry.

    Returns:
        `struct(metadata, errors)`: the content of the JSON file and the messages about the libraries without a license.
    """

    by_artifact = {}
    for label in sorted(libraries):
        coordinates = _coordinates(libraries[label])
        if coordinates:
            by_artifact.setdefault(":".join(coordinates[:2]), []).append(label)

    # A label wins over an artifact, and an artifact wins over `<group>:*`.
    own = [license for license in licenses if not license.transitive]
    named = {label: True for license in own for label in license.libraries}
    exact = {artifact: True for license in own for artifact in license.maven_artifacts}
    by_group = {}
    for artifact, labels in by_artifact.items():
        if artifact not in exact:
            by_group.setdefault(artifact.split(":")[0] + ":*", []).extend(labels)

    entries = []
    covered = {}
    for license in licenses:
        present = [
            label
            for artifact in license.maven_artifacts
            for label in by_artifact.get(artifact, by_group.get(artifact, []))
            if license.transitive or label not in named
        ] + [label for label in license.libraries if label in libraries]
        attached = license.attached_to in modules and (not license.products or product in license.products)
        if not present and not attached:
            continue
        version = license.version
        if present:
            coordinates = _coordinates(libraries[present[0]])
            if not license.transitive:
                for label in present:
                    if label in covered:
                        fail("the library %s has two licenses: %s and %s" % (label, covered[label], license.target))
                    covered[label] = license.target
            if not version and coordinates:
                version = coordinates[2]
        entries.append((license.name, license.target, license_fields(license) | {"version": version, "libraries": present}))

    errors = []
    for label in sorted(libraries):
        coordinates = _coordinates(libraries[label])
        if label not in covered and not (coordinates and coordinates[0].startswith(_JETBRAINS_GROUPS)):
            errors.append("%s (%s)" % (label, ":".join(coordinates) if coordinates else libraries[label][0]["file"]))
    return struct(
        metadata = {
            "libraries": [{"label": label, "jars": libraries[label]} for label in sorted(libraries)],
            "licenses": [fields for _, _, fields in sorted(entries, key = lambda entry: entry[:2])],
        },
        errors = errors,
    )

def _library_metadata_impl(ctx):
    libraries = {}
    modules = {}
    content = ctx.attr.content[DistContentInfo]
    for entry in content.library_jars.to_list():
        libraries[entry.label] = _library_jars(entry)
    for jar in content.module_jars.to_list():
        modules[str(jar.owner)] = True
    joined = join_library_metadata(ctx.attr.product, libraries, modules, ctx.attr.licenses[LibraryLicensesInfo].licenses.to_list())
    if joined.errors:
        fail("%s: the product has third-party libraries without a license. Add a `library_license` for each of them to %s:\n  %s" % (
            ctx.label,
            str(ctx.attr.licenses.label),
            "\n  ".join(joined.errors),
        ))
    out = ctx.actions.declare_file(ctx.label.name + ".json")
    ctx.actions.write(out, json.encode_indent(joined.metadata, indent = "  ") + "\n")
    return [DefaultInfo(files = depset([out]))]

library_metadata = rule(
    doc = """Writes the Maven data and the licenses of the libraries of one product to `<name>.json`.

A third-party library of the product without a `library_license` fails the analysis. The action has no input, because the
analysis knows every value: `MavenJarInfo` gives the coordinates without a read of the jar.""",
    implementation = _library_metadata_impl,
    attrs = {
        "content": attr.label(
            doc = "The content of the platform and of the bundled plugins of the product.",
            providers = [DistContentInfo],
            mandatory = True,
        ),
        "product": attr.string(doc = "The name of the product in the distribution plan.", mandatory = True),
        "licenses": attr.label(
            doc = "The `library_license_set` of the repository half that declares the product.",
            providers = [LibraryLicensesInfo],
            mandatory = True,
        ),
    },
)
