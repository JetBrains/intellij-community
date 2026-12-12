# platform

The platforms that a distribution is built for. A platform is one entry of `HOST_PLATFORMS` in
`community/build/host_platforms.bzl`. The crate holds every spelling of an OS and an architecture that the tools write.

| Value | Token | Other spellings |
| --- | --- | --- |
| `Os::MacOS` | `darwin` | `os_name` `macOS`, `manifest_name` `mac` |
| `Os::Linux` | `linux` | `os_name` `Linux`, `manifest_name` `linux` |
| `Os::Windows` | `windows` | `os_name` `Windows`, `manifest_name` `windows` |
| `Arch::X64` | `x64` | `dir_name` `amd64` |
| `Arch::AArch64` | `aarch64` | `dir_name` `aarch64` |

`Platform::ALL` lists the six platforms in the order of `HOST_PLATFORMS`. A platform displays as its token.

## Supported subset

| Input | Accepted | Refused |
| --- | --- | --- |
| `Platform::parse` | a token of `HOST_PLATFORMS`, `<os>_<arch>` | every other text, such as `macos_x64`, `linux_arm64` or `darwin`. The error is `"<text>" is not a host platform such as darwin_aarch64`. |
| `Platform::host` | macOS, Linux and Windows on x86_64 or aarch64 | every other host. The error names the OS or the architecture. |
