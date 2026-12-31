# sbom

The tool writes the software bill of materials of one distribution to `--output`, as an SPDX 2.3 JSON document. One run
describes one artifact. Equal input gives equal bytes.

## The document

- The root package is the artifact. It contains the unpacked runtime `./jbr/**` and each jar that merges a library.
- The runtime is a variant of the OpenJDK whose version starts the version of the runtime. The runtime has no Chromium.
  JCEF is a library, so the library metadata describes it.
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
| `--artifact-checksums` | Replaces `--artifact`: the name and the checksums that `artifact-directory checksums` writes. |
| `--product-code`, `--build-number` | The product code, and the file with the build number. The version of the product is `<code>-<number>`. |
| `--download-url` | Optional. The URL of the directory that users download the artifact from. |
| `--namespace` | The start of the document namespace, before `/SPDX-2.3/<name>.spdx`. |
| `--creator` | The creator of the document and the supplier of the product, such as `Organization: <name>`. |
| `--build-date` | The build date in seconds since the epoch. |
| `--application-info` | The application info of the product. It states whether the build is an EAP. |
| `--host-application-info` | Optional. The application info of the host product of a frontend. |
| `--eula`, `--eap-eula` | `eua.html` and `euaEap.html` of the platform: the license of the products and the libraries of JetBrains. An EAP takes the second one. |
| `--library-metadata` | The output of the rule `library_metadata` for the product. |
| `--content` | The layout of the runtime module repository. The tool reads the `path`, the `label` and the `libraryFile` of each library. |
| `--jar-checksums` | The table that `dist-installer jar-checksums` writes. |
| `--runtime-checksums` | `archive-checksums.json` of the runtime, with the name, the checksums, the version and the URL of its archive. An artifact without a bundled runtime does not state it. |
| `--output` | The document. |

## Refusals

The exit code is 2 for an invalid command line and 1 for invalid input.

| Input | Message |
|---|---|
| A library of the content that the metadata does not have | `the distribution has the library <label>, and the library metadata does not` |
| A local library without a license | `the library <label> has no license. Add a library_license for it` |
| A library that two license entries cover | `the library <label> has two licenses` |
| An identifier that is not in the SPDX license list | `"<identifier>" is not an SPDX license expression` |
| A URL that does not end with the Maven path of the coordinates | `the URL <url> is not the URL of <coordinates>` |
| A runtime version in another form | `the version of the runtime is not <Java version>b<build>: <version>` |
| A user agreement with a character reference | `the text has a character reference, which the tool does not decode` |

The rule `library_metadata` refuses a third-party library without a license. So a Maven library without a license entry is
a library of JetBrains.
