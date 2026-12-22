# nativesig

The code signature of a native file: the kind of the file, its signature state, and the fingerprint of the signer
certificate. The native files tool signs and checks its outputs with it. The installer checks find the unsigned native
entries of the jars of a home with it. Rustdoc states each public item and its contract.

## Supported subset

- A macOS file is a little-endian thin Mach-O binary or a universal binary of up to 20 architectures. Only an
  executable, a dynamic library or a bundle has a kind. A Mach-O binary is signed only when each architecture has a CMS
  blob, and an executable must also set the hardened runtime flag (`CS_RUNTIME`). An ad hoc signature has no CMS blob,
  so it is unsigned.
- A Windows file is a file named `*.exe` or `*.dll`. It must be a PE32 or PE32+ file. It is signed when its certificate
  table holds a PKCS #7 signature.
- A PowerShell script is a file under `bin/` named `*.ps1` (selected by `home_kind` and `candidate_kind`). It is signed
  when it carries a `# SIG # Begin signature block` ... `# SIG # End signature block` with Base64 PKCS #7 `SignedData`.
- A loose Windows file or PowerShell script below a `*.framework/` directory has no kind for `home_kind`. The signature
  of the framework seals each file, so a Windows signature makes it invalid. A Mach-O binary there keeps its kind.
- The CMS reader reads tags of one octet, definite lengths of up to four octets, and the indefinite length of a
  constructed element. The signer info must name its certificate by the issuer and the serial number.

## Refusals

| Input | Refused by | Result |
|---|---|---|
| A Mach-O header, load command, code signature or blob wrapper outside the file | `kind`, `state` | The error names the part. |
| A `*.exe` or `*.dll` file that is not a PE file, or a certificate table without a PKCS #7 signature | `state` | The error names the reason. |
| A PowerShell script with invalid UTF-8/UTF-16 or a malformed `# SIG # Begin signature block` | `state` | The error names the reason. |
| A CMS blob outside the BER subset, a signer named by a subject key identifier, or no certificate of the signer | `signer_fingerprint` | `cannot read the CMS signature` and the reason. |

## Public items

| Item | Description |
|---|---|
| `enum Kind` | `Mac`, `Windows`, or `PowerShell`: the file kinds that a signing client signs. |
| `enum State<'a>` | `Unsigned`, or `Signed` with the CMS `SignedData` of each architecture of a Mach-O binary, of a PE file, or of a PowerShell script. |
| `kind(&str, &[u8]) -> Result<Option<Kind>>` | The kind of a file from its name and its bytes. The content decides a macOS file, the name a Windows file. |
| `home_kind(&str, &[u8]) -> Result<Option<Kind>>` | The kind of a loose file below an IDE home, adding `Kind::PowerShell` for `bin/**/*.ps1`. A file of a framework is `Kind::Mac` or has no kind. |
| `candidate_kind(&str, &[u8]) -> Result<Option<Kind>>` | The kind of a signing candidate, adding `Kind::PowerShell` for `*.ps1`. |
| `state(Kind, &[u8]) -> Result<State<'_>>` | The signature state of a file of a kind. |
| `signer_fingerprint(&[u8]) -> Result<String>` | The lowercase hex SHA-256 digest of the signer certificate of a CMS `SignedData`. |
| `HEAD_LENGTH: usize` | The length of the head that `may_have_kind` reads: 4. |
| `may_have_kind(&str, &[u8]) -> bool` | Whether `kind` can accept a file from its name and its first bytes. A caller that reads many files reads a whole file only when this is true. |
| `may_have_home_kind(&str, &[u8]) -> bool` | Whether `home_kind` can accept a loose home file from its relative path and its first bytes. |
| `is_in_framework(&str) -> bool` | Whether a directory of a relative path is a macOS framework, `*.framework`. A caller that selects loose files with `kind` checks it too. |
