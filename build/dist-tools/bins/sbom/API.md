# sbom

The tool writes the software bill of materials of one distribution to `--output`, as an SPDX 2.3 JSON document. One run
describes one artifact. Equal input gives equal bytes.

## The document

- The root package is the artifact. It contains the unpacked runtime `./jbr/**` and each jar that merges a library.
- A jar depends on the package of each library that it merges. The package describes the first jar of the library, which
  is the artifact itself. The document does not name the other jars of the library.
- Libraries with equal coordinates share a package. The local jars of one license entry also share a package.
- A library with a Maven repository has a package URL, a SHA-256 and a download location. The document does not name the
  private repository.
- A library without Maven coordinates has the name and the version of its license entry. A local jar of JetBrains has the
  name of its file and the version of the product.
- A value that the tool does not know is `NOASSERTION`.

## Options

| Option | Value |
|---|---|
| `--artifact` | The file that the document describes. The file name is the name of the document. |
| `--name` | The name of a distribution without an artifact. It replaces `--artifact`. The root package then has no license and no content. |
| `--version` | The version of the product, such as `IU-271.1`. |
| `--download-url` | Optional. The URL of the artifact. |
| `--namespace` | The start of the document namespace, before `/SPDX-2.3/<name>.spdx`. |
| `--creator` | The creator of the document and the supplier of the product, such as `Organization: <name>`. |
| `--created` | The build date, as `YYYY-MM-DDThh:mm:ssZ`. |
| `--eula` | `eua.html` or `euaEap.html` of the platform: the license of the products and the libraries of JetBrains. |
| `--license` | Optional. A JSON file with the `name`, `text`, `url` and `copyrightText` of the license of another vendor. |
| `--library-metadata` | The output of the rule `library_metadata` for the product. |
| `--content` | The layout of the runtime module repository. The tool reads the `path`, the `label` and the `libraryFile` of each library. |
| `--jar-checksums` | The table that `dist-installer jar-checksums` writes. |
| `--home` | Replaces `--jar-checksums`, and can repeat. The tool computes the checksums of the jars in these directories. |
| `--runtime-checksums` | `archive-checksums.json` of the runtime archive. |
| `--runtime-archive` | Replaces `--runtime-checksums`. The tool computes the checksums of the archive. |
| `--runtime-platform`, `--runtime-version`, `--runtime-url` | The platform, such as `linux_x64`, the version and the URL of the runtime. |
| `--cef-version`, `--jcef-revision`, `--openjdk-tag` | The versions of the projects that the runtime is built from. |
| `--output` | The document. |

A distribution without a bundled runtime states no option from `--runtime-checksums` to `--openjdk-tag`.

## Refusals

The exit code is 2 for an invalid command line and 1 for invalid input.

| Input | Message |
|---|---|
| A library of the content that the metadata does not have | `the distribution has the library <label>, and the library metadata does not` |
| A local library without a license | `the library <label> has no license. Add a library_license for it` |
| A library that two license entries cover | `the library <label> has two licenses` |
| An identifier that is not in the SPDX license list | `"<identifier>" is not an SPDX license expression` |
| A URL that does not end with the Maven path of the coordinates | `the URL <url> is not the URL of <coordinates>` |
| A user agreement with a character reference | `the text has a character reference, which the tool does not decode` |

The rule `library_metadata` refuses a third-party library without a license. So a Maven library without a license entry is
a library of JetBrains.
