// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The command line of the installer checks.

use std::ffi::OsString;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, anyhow, bail};
use appinfo::plugin_stamps::CompatibleBuildRange;
use codesign::ClientOptions;
use nativesign::home::SignHomeRequest;
use nativesign::overlay::Input as OverlayInput;
use nativesign::signing::KindFilter;
use nsis::WindowsArch;
use serde::Serialize;
use tararchive::StripPath;

use crate::check_archive::CheckArchiveRequest;
use crate::primitives::{
    BuildNumberSource, HelpPluginRequest, NsisAppInfoSource, NsisCommandRequest, NsisUninstallerSigningRequest, ProductSource,
    SignNativeJarRequest, SignNativeJarTarget, SignUninstallerCommandRequest, SignUninstallerOptions,
};
use crate::{
    archive_signatures, check_archive, class_files, cross_platform_zip, installer_jars, jar_checksums, junk_files, native_signatures,
    plugin_versions, primitives, searchable_options,
};

const USAGE: &str = "usage: dist-installer <command> [options]

  junk-files (--dir=<dir> | --layout=<file>) [--out=<file>] [--format=text|json]
                                                  check an installer home or resolved layout for junk files
  native-signatures (--dir=<dir> | --layout=<file>) [--out=<file>] [--format=text|json]
                                                  check the native files in the jars of an installer home or resolved layout for signatures
  archive-signatures (--dir=<dir> | --layout=<file>) [--out=<file>] [--format=text|json]
                                                  check the macOS files in the archives that the installer build does not sign
  check-class-files (--dir=<dir> | --layout=<file>) --rules=<file>... [--out=<file>] [--format=text|json]
                                                  check class files against version and path rules
  plugin-repository-xml --spec=<file> --dir=<dir> [--format=text|json]
                                                  write plugins.xml and bundle descriptors from a JSON specification
  blockmap --file=<zip>... [--format=text|json]
                                                  write <zip>.blockmap.zip and <zip>.hash.json beside each zip
  help-plugin (--application-info=<file> | --product-name=<name>)
              (--build-number=<value> | --build-number-file=<file>) [--plugin-version=<version>]
              --main-jar=<file> [--lib-jar=<file>]... --topics=<dir> [--images=<dir>] --search=<dir>
              [--zh-cn-topics=<dir> --zh-cn-search=<dir>] [--expected-directory=<name>] --out=<file>
              [--format=text|json]
                                                  write an offline help plugin zip
  keymap-plugins --keymaps=<dir> --build-number=<value> --out=<dir> [--format=text|json]
                                                  write the six keymap plugin zips into --out
  sign-native-jar (--library=<jar> | --candidates=<zip>) (--overlay=<zip> | --out=<jar>)
                  --sign-client=<exe> --sign-options=<file> --sign-credentials=<file>
                  [--kinds=all|mac|windows] [--allow-unsigned] [--signed-files=<list>]
                  [--cache-dir=<dir>] [--format=text|json]
                                                  sign unsigned native entries of a jar into an overlay or signed jar
  sign-uninstaller --target=<file> --copy-out=<file> --work-dir=<dir> --sign-client=<exe>
                   (--sign-options=<file> | --content-type=<mime> [--extension=<k=v>]...)
                   [--sign-credentials=<file>] [--format=text|json]
                                                  sign an NSIS uninstaller, copy it to --copy-out, and restore --target
  searchable-options --spec=<file> [--format=text|json]
                                                  inject searchable options into the jars of a JPS distribution
  installer-jars [--options=<dir>] --layout=<file> --application-info-module=<module>
                 (--home=<dir> | --home-spec=<file>) [--base=<dir>]... --plugin-stamps=<file>
                 --build-number-file=<file> --compatible-build-range=<range> --out=<dir> [--format=text|json]
                                                  write the installer jars with searchable options and plugin versions
  plugin-versions --layout=<file> --content=<file> --plugin-stamps=<file> --build-number-file=<file>
                  --compatible-build-range=<range> [--out=<file>] [--format=text|json]
                                                  check the versions and the ranges of the bundled plugins of an installer
  tar-gz --out=<file> --root=<name> --dir=<dir>... [--exec-glob=<glob>]... --mtime=<seconds> [--format=text|json]
                                                  pack directories into a deterministic POSIX .tar.gz archive
  zip-dir --out=<file> (--spec=<file> | [--root=<prefix>] --dir=<dir>...) [--store | --compression-level=<0-9>]
          [--mtime=<seconds>] [--format=text|json]
                                                  pack directories or a JSON manifest into a deterministic .zip archive
  nsis --dir=<dir>... --nsis-dir=<dir> --nsis-conf-dir=<dir> [--community-dir=<dir>] --image=<file-or-dir>...
       [--custom-nsi=<file>]... (--application-info=<file> | --manufacturer=<name> --full-name=<name>
       --major-version=<v> --minor-version=<v> [--product-version=<v>] [--is-eap])
       (--build-number=<value> | --build-number-file=<file>) --mtime=<seconds> --arch=<x64|aarch64>
       --base-file-name=<name> --product-code=<code> [--associate-ipr] [--file-association=<ext>]...
       [--full-name=<name>] [--alternative-full-name=<name>] [--uninstall-feedback-url=<url>]
       [--install-dir-name=<name>] [--system-selector=<name>] [--exclude-runtime=<path>]... [--log-dir=<dir>]
       [--uninstaller-out=<file>] [--uninstaller-sign-client=<exe> (--sign-options=<file> | --content-type=<mime>
       [--extension=<k=v>]...) [--sign-credentials=<file>]] --out=<file> [--format=text|json]
                                                  build a Windows NSIS .exe installer with parallel LZMA compression
  check-nsis-zip --exe=<file> --zip=<file> [--out=<file>] [--format=text|json]
                                                  verify that a Windows NSIS .exe installer matches a .win.zip archive
  extract-plugin-descriptor --jar=<jar>... --out=<file> [--format=text|json]
                                                  extract META-INF/plugin.xml from plugin jars
  filter-builtin-modules --in=<file> --out=<file> [--allow-plugin-alias=<alias>]... [--clear-file-extensions] [--format=text|json]
                                                  filter builtinModules.json plugin aliases and file extensions
  jar-checksums --layout=<file> --content=<file> --out=<file> [--format=text|json]
                                                  write SHA-256 and SHA-1 checksums for every jar in runtime-module-repository-layout.json
  check-archive --archive=<file> [--root=<prefix>] [--product-info-path=<rel>] [--is-language-server]
                [--exec-glob=<glob>]... [--format=text|json]
                                                  validate product-info.json paths and executable permissions in a .tar.gz, .zip, or .sit archive
  unzip --archive=<file> --out=<dir> [--strip-prefix=<prefix>] [--format=text|json]
                                                  extract a .zip or .sit archive into --out in parallel
  untar --archive=<file> --out=<dir> [--strip-prefix=<prefix> | --strip-components=<n>] [--format=text|json]
                                                  extract a .tar.gz archive into --out
  sign-home --dir=<dir>... --kinds=mac|windows [--force-path=<path>]... [--mtime=<seconds>]
            --sign-client=<exe> --sign-options=<file> --sign-credentials=<file>
            [--cache-dir=<dir>] [--allow-unsigned] [--format=text|json]
                                                  sign unsigned and forced native binaries in place across installer directories
  cross-platform-zip --spec=<file> --out=<file> [--format=text|json]
                                                  build a deterministic cross-platform portable .zip archive from a JSON spec";

const JUNK_FILES_USAGE: &str = "usage: dist-installer junk-files (--dir=<dir> | --layout=<file>) [--out=<file>] [--format=text|json]

Fails when a path below a directory or resolved layout has the name __MACOSX or .DS_Store, in any case. It names each such path. When
--out is given, it writes the empty output file after the check passes.

  --dir=<dir>           the directory to check, such as an installer home
  --layout=<file>       the resolved-layout.json to check without copying a home
  --out=<file>          optional: the empty file that the check writes when it passes
  --format=text|json    optional: output format, default text";

const ARCHIVE_SIGNATURES_USAGE: &str =
    "usage: dist-installer archive-signatures (--dir=<dir> | --layout=<file>) [--out=<file>] [--format=text|json]

Fails when a zip or a tar.gz below a directory or resolved layout, also a nested one, has a macOS binary without a signature. It names
each such binary. It leaves out the direct entries of a .jar and an .egg file, which native-signatures checks.

  --dir=<dir>           the directory to check, such as an installer home
  --layout=<file>       the resolved-layout.json to check without copying a home
  --out=<file>          optional: the empty file that the check writes when it passes
  --format=<text|json>  optional: the output format (default: text)";

const NATIVE_SIGNATURES_USAGE: &str =
    "usage: dist-installer native-signatures (--dir=<dir> | --layout=<file>) [--out=<file>] [--format=text|json]

Fails when an entry of a jar below a directory or resolved layout is a macOS or a Windows binary without a signature. It names each such
entry. When --out is given, it writes the empty output file after the check passes.

  --dir=<dir>           the directory to check, such as an installer home
  --layout=<file>       the resolved-layout.json to check without copying a home
  --out=<file>          optional: the empty file that the check writes when it passes
  --format=text|json    optional: output format, default text";

const CHECK_CLASS_FILES_USAGE: &str =
    "usage: dist-installer check-class-files (--dir=<dir> | --layout=<file>) --rules=<file>... [--out=<file>] [--format=text|json]

Checks class files in a directory or resolved layout, its jars, and nested jars against rule files. It names each problem and unmatched
version rule. When --out is given, it writes an empty output file after all checks pass.

  --dir=<dir>           the home of a distribution export, which the paths of the rules are relative to
  --layout=<file>       the resolved-layout.json to check without copying a home
  --rules=<file>        repeatable: a rule file of community/build/class-file-rules/ or build/class-file-rules/, read in order
  --out=<file>          optional: the empty file that the check writes when it passes
  --format=text|json    optional: output format, default text";

const PLUGIN_REPOSITORY_XML_USAGE: &str = "usage: dist-installer plugin-repository-xml --spec=<file> --dir=<dir> [--format=text|json]

Writes plugins.xml and optional bundle descriptors into --dir from a JSON specification file.

  --spec=<file>         JSON specification with buildNumber, plugins, and optional bundles
  --dir=<dir>           target repository directory where plugins.xml and bundles/*.json are written
  --format=text|json    optional: output format, default text";

const BLOCKMAP_USAGE: &str = "usage: dist-installer blockmap --file=<zip>... [--format=text|json]

Writes <zip>.blockmap.zip and <zip>.hash.json beside each plugin zip.

  --file=<zip>          repeatable: plugin zip file to index
  --format=text|json    optional: output format, default text";

const HELP_PLUGIN_USAGE: &str = "usage: dist-installer help-plugin (--application-info=<file> | --product-name=<name>)
    (--build-number=<value> | --build-number-file=<file>) [--plugin-version=<version>]
    --main-jar=<file> [--lib-jar=<file>]... --topics=<dir> [--images=<dir>] --search=<dir>
    [--zh-cn-topics=<dir> --zh-cn-search=<dir>] [--expected-directory=<name>] --out=<file>
    [--format=text|json]

Writes the offline help plugin zip <ProductWithoutSpaces>Help.zip.

  --application-info=<file>   ApplicationInfo.xml (mutually exclusive with --product-name)
  --product-name=<name>       full product name (mutually exclusive with --application-info)
  --build-number=<value>      product build number (mutually exclusive with --build-number-file)
  --build-number-file=<file>  file containing the product build number
  --plugin-version=<version>  optional: explicit plugin version
  --main-jar=<file>           compiled jar or classes directory of intellij.builtInHelp
  --lib-jar=<file>            repeatable: runtime library jar of intellij.builtInHelp
  --topics=<dir>              topics/ directory
  --images=<dir>              optional: images/ directory
  --search=<dir>              search/ directory
  --zh-cn-topics=<dir>        optional: zh-cn/topics/ directory (requires --zh-cn-search)
  --zh-cn-search=<dir>        optional: zh-cn/search/ directory (requires --zh-cn-topics)
  --expected-directory=<name> optional: expected top-level plugin directory name
  --out=<file>                output zip path
  --format=text|json          optional: output format, default text";

const KEYMAP_PLUGINS_USAGE: &str =
    "usage: dist-installer keymap-plugins --keymaps=<dir> --build-number=<value> --out=<dir> [--format=text|json]

Writes the six keymap plugin zips into --out from the <keymap>.xml files in --keymaps.

  --keymaps=<dir>        directory containing <keymap>.xml files
  --build-number=<value> product build number (part before the last dot becomes since-build)
  --out=<dir>            target directory where keymap plugin zips are written
  --format=text|json     optional: output format, default text";

const SIGN_NATIVE_JAR_USAGE: &str =
    "usage: dist-installer sign-native-jar (--library=<jar> | --candidates=<zip>) (--overlay=<zip> | --out=<jar>)
    --sign-client=<exe> --sign-options=<file> --sign-credentials=<file>
    [--kinds=all|mac|windows] [--allow-unsigned] [--signed-files=<list>] [--cache-dir=<dir>] [--format=text|json]

Signs unsigned native entries of a jar or candidate zip and writes an overlay zip or a signed jar.

  --library=<jar>             library jar whose native entries are signed (mutually exclusive with --candidates)
  --candidates=<zip>          candidate zip whose entries are signed (requires --overlay)
  --overlay=<zip>             output overlay zip holding only signed entries (mutually exclusive with --out)
  --out=<jar>                 output jar holding all entries with signed natives replaced (requires --library)
  --sign-client=<exe>         path to the JetBrains signing client executable
  --sign-options=<file>       key=value signing options file
  --sign-credentials=<file>   signing credentials file
  --kinds=all|mac|windows     optional: native binary kinds to sign, default all
  --allow-unsigned            optional: skip signature verification of signed outputs (development mode only)
  --signed-files=<list>       optional: output text file listing signed entry names
  --cache-dir=<dir>           optional: content-addressed single-flight disk cache directory (requires --overlay)
  --format=text|json          optional: output format, default text";

const SIGN_UNINSTALLER_USAGE: &str =
    "usage: dist-installer sign-uninstaller --target=<file> --copy-out=<file> --work-dir=<dir> --sign-client=<exe>
    (--sign-options=<file> | --content-type=<mime> [--extension=<k=v>]...)
    [--sign-credentials=<file>] [--format=text|json]

Moves --target into --work-dir as Uninstall.exe, signs it with --sign-client, copies the signed file to --copy-out,
and restores it to --target.

  --target=<file>             uninstaller file path supplied by NSIS (%1 in !uninstfinalize)
  --copy-out=<file>           destination path for the published signed uninstaller copy
  --work-dir=<dir>            working directory where Uninstall.exe is staged and signed
  --sign-client=<exe>         path to the JetBrains signing client executable
  --sign-options=<file>       signing options file (mutually exclusive with --content-type and --extension)
  --content-type=<mime>       Windows signing content type (mutually exclusive with --sign-options)
  --extension=<k=v>           optional repeatable: signing client extension (requires --content-type)
  --sign-credentials=<file>   optional: credentials file; when omitted, --sign-client inherits the process environment
  --format=text|json          optional: output format, default text";

const SEARCHABLE_OPTIONS_USAGE: &str = "usage: dist-installer searchable-options --spec=<file> [--format=text|json]

Injects searchable options into jars of a JPS distribution in place.

  --spec=<file>       JSON array of { jar, entries: [{ name, file }] }
  --format=text|json  optional: output format, default text";

const INSTALLER_JARS_USAGE: &str =
    "usage: dist-installer installer-jars [--options=<dir>] --layout=<file> --application-info-module=<module>
    (--home=<dir> | --home-spec=<file>) [--base=<dir>]... --plugin-stamps=<file> --build-number-file=<file>
    --compatible-build-range=<range> --out=<dir> [--format=text|json]

Writes the jars of an installer with their searchable options, and with the version and the range of each bundled plugin.
It preserves any --base trees. A bundled plugin without a line in --plugin-stamps or without a main jar fails.

  --options=<dir>                     optional: output directory of traverseUI containing content.json
  --layout=<file>                     runtime module repository layout JSON
  --application-info-module=<module>  core plugin module whose jar receives com.intellij options
  --home=<dir>                        composed IDE home directory (mutually exclusive with --home-spec)
  --home-spec=<file>                  JSON spec referencing local-layout.json and runfiles (mutually exclusive with --home)
  --base=<dir>                        optional repeatable replacement tree whose jars take the place of the home jars
  --plugin-stamps=<file>              table of <main module>\\t<version suffix>\\t<range> lines
  --build-number-file=<file>          file containing the product build number
  --compatible-build-range=<range>    range of a plugin that states none: EXACT or NEWER_WITH_SAME_BASELINE
  --out=<dir>                         output replacement tree directory
  --format=text|json                  optional: output format, default text";

const PLUGIN_VERSIONS_USAGE: &str = "usage: dist-installer plugin-versions --layout=<file> --content=<file> --plugin-stamps=<file>
    --build-number-file=<file> --compatible-build-range=<range> [--out=<file>] [--format=text|json]

Fails when a bundled plugin does not state the version and the range of its published zip. It names each such plugin. It reads
only plugins/plugin-classpath.txt of the installer.

  --layout=<file>                   the resolved-layout.json of the installer
  --content=<file>                  runtime module repository layout JSON
  --plugin-stamps=<file>            table of <main module>\\t<version suffix>\\t<range> lines
  --build-number-file=<file>        file containing the product build number
  --compatible-build-range=<range>  range of a plugin that states none: EXACT or NEWER_WITH_SAME_BASELINE
  --out=<file>                      optional: the empty file that the check writes when it passes
  --format=text|json                optional: output format, default text";

const TAR_GZ_USAGE: &str = "usage: dist-installer tar-gz --out=<file> --root=<name> --dir=<dir>...
    [--exec-glob=<glob>]... --mtime=<seconds> [--format=text|json]

Packs one or more directories into a deterministic POSIX .tar.gz archive under --root using parallel gzip compression.

  --out=<file>        output .tar.gz archive path
  --root=<name>       single-segment root directory name inside the archive
  --dir=<dir>         repeatable: source directory to pack
  --exec-glob=<glob>  optional repeatable: Java glob pattern (without glob:) for files marked executable (0755)
  --mtime=<seconds>   modification time of every entry, in seconds since the Unix epoch
  --format=text|json  optional: output format, default text";

const ZIP_DIR_USAGE: &str = "usage:
  dist-installer zip-dir --out=<file> [--root=<prefix>] --dir=<dir>... [--store | --compression-level=<0-9>]
    [--mtime=<seconds>] [--format=text|json]
  dist-installer zip-dir --out=<file> --spec=<file> [--store | --compression-level=<0-9>]
    [--mtime=<seconds>] [--format=text|json]

Packs one or more directories or a JSON manifest into a deterministic .zip archive in parallel. In --dir mode, follows
symbolic links and writes linked files and directories as regular files, failing on broken or cyclic symbolic links. In
--spec mode, preserves symbolic links (symlinkTarget) and explicit Unix permissions (unixMode).

  --out=<file>                output .zip archive path
  --spec=<file>               JSON array of { archiveName, sourceFile | symlinkTarget, unixMode? } (mutually exclusive with --dir/--root)
  --root=<prefix>             optional: relative slash-separated root prefix inside the archive (requires --dir)
  --dir=<dir>                 repeatable: source directory to pack (mutually exclusive with --spec)
  --store                     optional: store entries uncompressed (level 0) instead of deflate (mutually exclusive with --compression-level)
  --compression-level=<0-9>   optional: deflate compression level 0..=9, default 6 (mutually exclusive with --store)
  --mtime=<seconds>           optional: modification time of every entry in seconds since the Unix epoch, default 0
  --format=text|json          optional: output format, default text";

const NSIS_USAGE: &str = "usage: dist-installer nsis --dir=<dir>... --nsis-dir=<dir> --nsis-conf-dir=<dir>
    [--community-dir=<dir>] --image=<file-or-dir>... [--custom-nsi=<file>]...
    (--application-info=<file> | --manufacturer=<name> --full-name=<name> --major-version=<v> --minor-version=<v>
      [--product-version=<v>] [--is-eap])
    (--build-number=<value> | --build-number-file=<file>) --mtime=<seconds> --arch=<x64|aarch64>
    --base-file-name=<name> --product-code=<code> [--associate-ipr] [--file-association=<ext>]...
    [--full-name=<name>] [--alternative-full-name=<name>] [--uninstall-feedback-url=<url>]
    [--install-dir-name=<name>] [--system-selector=<name>] [--exclude-runtime=<path>]...
    [--log-dir=<dir>] [--uninstaller-out=<file>]
    [--uninstaller-sign-client=<exe> (--sign-options=<file> | --content-type=<mime> [--extension=<k=v>]...)
      [--sign-credentials=<file>]]
    --out=<file> [--format=text|json]

Builds a Windows NSIS .exe installer from one or more directories using parallel LZMA compression.

  --dir=<dir>                      repeatable: distribution directory to pack, in order (later overrides earlier)
  --nsis-dir=<dir>                 extracted NSIS or NSISBI installation directory
  --nsis-conf-dir=<dir>            directory holding idea.nsi and NSIS templates
  --community-dir=<dir>            optional: community root passed to makensis as COMMUNITY_DIR
  --image=<file-or-dir>            repeatable: installer icon/bitmap file or directory
  --custom-nsi=<file>              optional repeatable: custom .nsi override copied into nsi-conf
  --application-info=<file>        ApplicationInfo.xml (mutually exclusive with --manufacturer/--major-version/--minor-version/--product-version/--is-eap)
  --manufacturer=<name>            short company name (with --major-version, --minor-version, --full-name)
  --major-version=<v>              product major version
  --minor-version=<v>              product minor version
  --product-version=<v>            optional: full version string for release install dir name (default <major>.<minor>)
  --is-eap                         optional: mark build as EAP
  --build-number=<value>           product build number (mutually exclusive with --build-number-file)
  --build-number-file=<file>       file containing the product build number
  --mtime=<seconds>                timestamp in seconds since the Unix epoch
  --arch=<x64|aarch64>             target Windows CPU architecture
  --base-file-name=<name>          launcher base file name (without 64.exe)
  --product-code=<code>            product code (e.g. IC, IU, GO)
  --associate-ipr                  optional: associate .ipr project files
  --file-association=<ext>         optional repeatable: file extension to associate
  --full-name=<name>               full product name (required when --application-info is omitted)
  --alternative-full-name=<name>   optional: alternative product name (MUI_PRODUCT_ALT)
  --uninstall-feedback-url=<url>   optional: uninstall feedback URL template
  --install-dir-name=<name>        optional: override install directory and shortcut name
  --system-selector=<name>         optional: override PRODUCT_PATHS_SELECTOR (defaults to product-info.json dataDirectoryName)
  --exclude-runtime=<path>         optional repeatable: runtime path under jbr/ to exclude
  --log-dir=<dir>                  optional: directory to copy generated nsi-conf scripts into
  --uninstaller-out=<file>         optional: destination path for published Uninstall.exe
  --uninstaller-sign-client=<exe>  optional: signing client executable for Uninstall.exe (requires --uninstaller-out)
  --sign-options=<file>            signing options file for uninstaller signing
  --content-type=<mime>            Windows signing content type for uninstaller signing
  --extension=<k=v>                optional repeatable: signing client extension (requires --content-type)
  --sign-credentials=<file>        optional: credentials file for uninstaller signing
  --out=<file>                     output .exe installer path
  --format=text|json               optional: output format, default text";

const CHECK_NSIS_ZIP_USAGE: &str = "usage: dist-installer check-nsis-zip --exe=<file> --zip=<file> [--out=<file>] [--format=text|json]

Verifies that the files embedded in a Windows NSIS .exe installer are byte-identical to a .win.zip archive
(excluding NSIS-only $PLUGINSDIR, bin/Uninstall.exe, and bin/Uninstall.exe.nsis).

  --exe=<file>          Windows NSIS .exe installer to inspect
  --zip=<file>          matching .win.zip archive
  --out=<file>          optional: empty file written only when the check passes
  --format=text|json    optional: output format, default text";

const EXTRACT_PLUGIN_DESCRIPTOR_USAGE: &str =
    "usage: dist-installer extract-plugin-descriptor --jar=<jar>... --out=<file> [--format=text|json]

Extracts META-INF/plugin.xml from the given plugin jars into --out. Fails when zero or multiple jars contain it.

  --jar=<jar>           repeatable: plugin jar to inspect
  --out=<file>          destination file path for META-INF/plugin.xml
  --format=text|json    optional: output format, default text";

const FILTER_BUILTIN_MODULES_USAGE: &str = "usage: dist-installer filter-builtin-modules --in=<file> --out=<file> [--allow-plugin-alias=<alias>]... [--clear-file-extensions] [--format=text|json]

Filters builtinModules.json in the same way as customizeBuiltinModulesAllowOnlySpecified.

  --in=<file>                   source builtinModules.json
  --out=<file>                  destination filtered JSON file
  --allow-plugin-alias=<alias>  repeatable: keep only these pluginAlias entries in layout
  --clear-file-extensions       optional: clear the fileExtensions list
  --format=text|json            optional: output format, default text";

const JAR_CHECKSUMS_USAGE: &str = "usage: dist-installer jar-checksums --layout=<file> --content=<file> --out=<file> [--format=text|json]

Computes SHA-256 and SHA-1 checksums for every jar listed in runtime-module-repository-layout.json directly from resolved-layout.json.

  --layout=<file>       resolved-layout.json of the distribution
  --content=<file>      runtime-module-repository-layout.json of the distribution
  --out=<file>          destination jar-checksums JSON file
  --format=text|json    optional: output format, default text";

const CHECK_ARCHIVE_USAGE: &str = "usage: dist-installer check-archive --archive=<file> [--root=<prefix>] [--product-info-path=<rel>] [--is-language-server] [--exec-glob=<glob>]... [--format=text|json]

Validates a .tar.gz, .zip, or .sit archive in one pass: checks product-info.json paths and owner-execute permissions for --exec-glob patterns.

  --archive=<file>           archive to inspect (.tar.gz, .tgz, .zip, .sit, or .jar)
  --root=<prefix>            optional: top-level path prefix inside the archive
  --product-info-path=<rel>  optional: path to product-info.json relative to --root
  --is-language-server       optional: language-server mode (skips svgIconPath, maps $APP_PACKAGE/Contents/ to root)
  --exec-glob=<glob>         repeatable: Java glob relative to --root that must have the owner-execute bit set
  --format=text|json         optional: output format, default text";

const UNZIP_USAGE: &str = "usage: dist-installer unzip --archive=<file> --out=<dir> [--strip-prefix=<prefix>] [--format=text|json]

Extracts a .zip or .sit archive into --out in parallel, restoring symbolic links and POSIX permissions.

  --archive=<file>         source .zip or .sit archive
  --out=<dir>              destination directory
  --strip-prefix=<prefix>  optional: leading slash-separated directory prefix to strip
  --format=text|json       optional: output format, default text";

const UNTAR_USAGE: &str =
    "usage: dist-installer untar --archive=<file> --out=<dir> [--strip-prefix=<prefix> | --strip-components=<n>] [--format=text|json]

Extracts a .tar.gz archive into --out, restoring symbolic links and POSIX permissions.

  --archive=<file>        source .tar.gz archive
  --out=<dir>             destination directory
  --strip-prefix=<prefix> optional: leading slash-separated directory prefix to strip
  --strip-components=<n>  optional: number of leading path components to strip
  --format=text|json      optional: output format, default text";

const SIGN_HOME_USAGE: &str =
    "usage: dist-installer sign-home --dir=<dir>... --kinds=mac|windows [--force-path=<path>]... [--mtime=<seconds>]
    --sign-client=<exe> --sign-options=<file> --sign-credentials=<file>
    [--cache-dir=<dir>] [--allow-unsigned] [--format=text|json]

Signs unsigned (and forced) native binaries in place across one or more installer directories.

  --dir=<dir>                 repeatable: directory to scan and sign in place
  --kinds=mac|windows         native binary kinds to sign (mac: loose Mach-O and .jar/.egg/.zip; windows: loose .exe/.dll and bin/**/*.ps1)
  --force-path=<path>         optional repeatable: file or directory inside --dir to re-sign even if already signed
  --mtime=<seconds>           optional: modification time in seconds since the Unix epoch applied to rewritten files
  --sign-client=<exe>         path to the JetBrains signing client executable
  --sign-options=<file>       key=value signing options file
  --sign-credentials=<file>   signing credentials file
  --cache-dir=<dir>           optional: content-addressed single-flight disk cache directory
  --allow-unsigned            optional: skip signature verification of signed outputs (development mode only)
  --format=text|json          optional: output format, default text";

const CROSS_PLATFORM_ZIP_USAGE: &str = "usage: dist-installer cross-platform-zip --spec=<file> --out=<file> [--format=text|json]

Assembles a deterministic cross-platform portable .zip archive from JPS distribution directories described by --spec.

  --spec=<file>         JSON specification of distAllDir, platform directories, plugins, extraFiles, and options
  --out=<file>          destination .zip archive path
  --format=text|json    optional: output format, default text";

/// The exit outcome of one command run.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Outcome {
    Passed,
    Failed,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum OutputFormat {
    Text,
    Json,
}

#[derive(Debug, Serialize)]
struct Report<'a> {
    ok: bool,
    command: &'a str,
    #[serde(skip_serializing_if = "Option::is_none")]
    error: Option<String>,
    problems: Vec<String>,
}

#[derive(Debug, Serialize)]
struct SuccessReport<'a, T> {
    ok: bool,
    command: &'a str,
    #[serde(flatten)]
    payload: T,
}

pub(crate) fn run(args: impl IntoIterator<Item = OsString>, output: &mut dyn Write) -> Result<Outcome> {
    let mut args = args.into_iter();
    let Some(command) = args.next() else {
        bail!("{USAGE}");
    };
    let command = command.to_string_lossy();
    if command == "--help" {
        writeln!(output, "{USAGE}")?;
        return Ok(Outcome::Passed);
    }
    run_command_with_output(&command, args.collect(), output)
}

#[cfg(test)]
pub(crate) fn run_command(command: &str, arguments: Vec<OsString>) -> Result<()> {
    match run_command_with_output(command, arguments, &mut std::io::stdout())? {
        Outcome::Passed => Ok(()),
        Outcome::Failed => bail!("{command} failed"),
    }
}

pub(crate) fn run_command_with_output(command: &str, arguments: Vec<OsString>, output: &mut dyn Write) -> Result<Outcome> {
    let json_errors = requested_json_format(&arguments);
    match dispatch_command(command, arguments, output) {
        Ok(outcome) => Ok(outcome),
        Err(error) if json_errors => {
            write_report(
                output,
                &Report {
                    ok: false,
                    command,
                    error: Some(format!("{error:#}")),
                    problems: Vec::new(),
                },
            )?;
            Ok(Outcome::Failed)
        }
        Err(error) => Err(error),
    }
}

fn requested_json_format(arguments: &[OsString]) -> bool {
    let mut found_json = false;
    for arg in arguments {
        if let Some(value) = arg.to_str().and_then(|text| text.strip_prefix("--format=")) {
            if value == "json" {
                found_json = true;
            } else {
                return false;
            }
        }
    }
    found_json
}

fn dispatch_command(command: &str, arguments: Vec<OsString>, output: &mut dyn Write) -> Result<Outcome> {
    match command {
        "junk-files" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{JUNK_FILES_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let target = check_target(&mut options, JUNK_FILES_USAGE)?;
            let out = optional_path(&mut options, "--out", JUNK_FILES_USAGE)?;
            let format = output_format(&mut options, JUNK_FILES_USAGE)?;
            finish(options, JUNK_FILES_USAGE)?;
            let result = match &target {
                CheckTarget::Dir(dir) => junk_files::check(dir),
                CheckTarget::Layout(layout) => junk_files::check_layout(layout),
            };
            finish_check(
                "junk-files",
                format,
                out.as_deref(),
                result,
                |error| {
                    error
                        .downcast_ref::<junk_files::Problems>()
                        .map_or_default(|problems| problems.paths().to_vec())
                },
                output,
            )
        }
        "native-signatures" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{NATIVE_SIGNATURES_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let target = check_target(&mut options, NATIVE_SIGNATURES_USAGE)?;
            let out = optional_path(&mut options, "--out", NATIVE_SIGNATURES_USAGE)?;
            let format = output_format(&mut options, NATIVE_SIGNATURES_USAGE)?;
            finish(options, NATIVE_SIGNATURES_USAGE)?;
            let result = match &target {
                CheckTarget::Dir(dir) => native_signatures::check(dir),
                CheckTarget::Layout(layout) => native_signatures::check_layout(layout),
            };
            finish_check(
                "native-signatures",
                format,
                out.as_deref(),
                result,
                |error| {
                    error
                        .downcast_ref::<native_signatures::Problems>()
                        .map_or_default(|problems| problems.entries().to_vec())
                },
                output,
            )
        }
        "archive-signatures" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{ARCHIVE_SIGNATURES_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let target = check_target(&mut options, ARCHIVE_SIGNATURES_USAGE)?;
            let out = optional_path(&mut options, "--out", ARCHIVE_SIGNATURES_USAGE)?;
            let format = output_format(&mut options, ARCHIVE_SIGNATURES_USAGE)?;
            finish(options, ARCHIVE_SIGNATURES_USAGE)?;
            let result = match &target {
                CheckTarget::Dir(dir) => archive_signatures::check(dir),
                CheckTarget::Layout(layout) => archive_signatures::check_layout(layout),
            };
            finish_check(
                "archive-signatures",
                format,
                out.as_deref(),
                result,
                |error| {
                    error
                        .downcast_ref::<archive_signatures::Problems>()
                        .map_or_default(|problems| problems.entries().to_vec())
                },
                output,
            )
        }
        "check-class-files" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{CHECK_CLASS_FILES_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let target = check_target(&mut options, CHECK_CLASS_FILES_USAGE)?;
            let rules: Vec<PathBuf> = options.take_all("--rules")?.into_iter().map(PathBuf::from).collect();
            let out = optional_path(&mut options, "--out", CHECK_CLASS_FILES_USAGE)?;
            let format = output_format(&mut options, CHECK_CLASS_FILES_USAGE)?;
            finish(options, CHECK_CLASS_FILES_USAGE)?;
            if rules.is_empty() {
                bail!("--rules is required\n{CHECK_CLASS_FILES_USAGE}");
            }
            let result = class_files::read_rules(&rules).and_then(|rules| match &target {
                CheckTarget::Dir(dir) => class_files::check(&rules, dir),
                CheckTarget::Layout(layout) => class_files::check_layout(&rules, layout),
            });
            finish_check(
                "check-class-files",
                format,
                out.as_deref(),
                result,
                |error| {
                    error
                        .downcast_ref::<class_files::Problems>()
                        .map_or_default(|problems| problems.lines().to_vec())
                },
                output,
            )
        }
        "plugin-repository-xml" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{PLUGIN_REPOSITORY_XML_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let spec = required(&mut options, "--spec", PLUGIN_REPOSITORY_XML_USAGE)?;
            let dir = required(&mut options, "--dir", PLUGIN_REPOSITORY_XML_USAGE)?;
            let format = output_format(&mut options, PLUGIN_REPOSITORY_XML_USAGE)?;
            finish(options, PLUGIN_REPOSITORY_XML_USAGE)?;
            finish_primitive(
                "plugin-repository-xml",
                format,
                primitives::plugin_repository_xml(&spec, &dir),
                output,
            )
        }
        "blockmap" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{BLOCKMAP_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let files: Vec<PathBuf> = options.take_all("--file")?.into_iter().map(PathBuf::from).collect();
            let format = output_format(&mut options, BLOCKMAP_USAGE)?;
            finish(options, BLOCKMAP_USAGE)?;
            if files.is_empty() {
                bail!("--file is required\n{BLOCKMAP_USAGE}");
            }
            if files.iter().any(|file| file.as_os_str().is_empty()) {
                bail!("--file must not be empty\n{BLOCKMAP_USAGE}");
            }
            finish_primitive("blockmap", format, primitives::write_blockmaps(&files), output)
        }
        "help-plugin" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{HELP_PLUGIN_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let application_info = optional_path(&mut options, "--application-info", HELP_PLUGIN_USAGE)?;
            let product_name = optional_string(&mut options, "--product-name", HELP_PLUGIN_USAGE)?;
            let build_number = optional_string(&mut options, "--build-number", HELP_PLUGIN_USAGE)?;
            let build_number_file = optional_path(&mut options, "--build-number-file", HELP_PLUGIN_USAGE)?;
            let plugin_version = optional_string(&mut options, "--plugin-version", HELP_PLUGIN_USAGE)?;
            let main_jar = required(&mut options, "--main-jar", HELP_PLUGIN_USAGE)?;
            let lib_jars: Vec<PathBuf> = options.take_all("--lib-jar")?.into_iter().map(PathBuf::from).collect();
            let topics = required(&mut options, "--topics", HELP_PLUGIN_USAGE)?;
            let images = optional_path(&mut options, "--images", HELP_PLUGIN_USAGE)?;
            let search = required(&mut options, "--search", HELP_PLUGIN_USAGE)?;
            let zh_cn_topics = optional_path(&mut options, "--zh-cn-topics", HELP_PLUGIN_USAGE)?;
            let zh_cn_search = optional_path(&mut options, "--zh-cn-search", HELP_PLUGIN_USAGE)?;
            let expected_directory = optional_string(&mut options, "--expected-directory", HELP_PLUGIN_USAGE)?;
            let out = required(&mut options, "--out", HELP_PLUGIN_USAGE)?;
            let format = output_format(&mut options, HELP_PLUGIN_USAGE)?;
            finish(options, HELP_PLUGIN_USAGE)?;

            let product = match (application_info, product_name) {
                (Some(path), None) => ProductSource::ApplicationInfo(path),
                (None, Some(name)) => ProductSource::ProductName(name),
                (Some(_), Some(_)) => bail!("--application-info and --product-name are mutually exclusive\n{HELP_PLUGIN_USAGE}"),
                (None, None) => bail!("--application-info or --product-name is required\n{HELP_PLUGIN_USAGE}"),
            };
            let build_number = match (build_number, build_number_file) {
                (Some(value), None) => BuildNumberSource::Value(value),
                (None, Some(path)) => BuildNumberSource::File(path),
                (Some(_), Some(_)) => bail!("--build-number and --build-number-file are mutually exclusive\n{HELP_PLUGIN_USAGE}"),
                (None, None) => bail!("--build-number or --build-number-file is required\n{HELP_PLUGIN_USAGE}"),
            };
            let request = HelpPluginRequest {
                product,
                build_number,
                plugin_version,
                expected_directory,
                main_jar,
                lib_jars,
                topics,
                images,
                search,
                zh_cn_topics,
                zh_cn_search,
                out,
            };
            finish_primitive("help-plugin", format, primitives::help_plugin(&request), output)
        }
        "keymap-plugins" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{KEYMAP_PLUGINS_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let keymaps = required(&mut options, "--keymaps", KEYMAP_PLUGINS_USAGE)?;
            let build_number = required_string(&mut options, "--build-number", KEYMAP_PLUGINS_USAGE)?;
            let out = required(&mut options, "--out", KEYMAP_PLUGINS_USAGE)?;
            let format = output_format(&mut options, KEYMAP_PLUGINS_USAGE)?;
            finish(options, KEYMAP_PLUGINS_USAGE)?;
            finish_primitive(
                "keymap-plugins",
                format,
                primitives::write_keymap_plugins(&keymaps, &build_number, &out),
                output,
            )
        }
        "sign-native-jar" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{SIGN_NATIVE_JAR_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let library = optional_path(&mut options, "--library", SIGN_NATIVE_JAR_USAGE)?;
            let candidates = optional_path(&mut options, "--candidates", SIGN_NATIVE_JAR_USAGE)?;
            let overlay = optional_path(&mut options, "--overlay", SIGN_NATIVE_JAR_USAGE)?;
            let out = optional_path(&mut options, "--out", SIGN_NATIVE_JAR_USAGE)?;
            let client = required(&mut options, "--sign-client", SIGN_NATIVE_JAR_USAGE)?;
            let sign_options = required(&mut options, "--sign-options", SIGN_NATIVE_JAR_USAGE)?;
            let credentials = required(&mut options, "--sign-credentials", SIGN_NATIVE_JAR_USAGE)?;
            let signed_files = optional_path(&mut options, "--signed-files", SIGN_NATIVE_JAR_USAGE)?;
            let cache_dir = optional_path(&mut options, "--cache-dir", SIGN_NATIVE_JAR_USAGE)?;
            let kinds = kind_filter(&mut options, SIGN_NATIVE_JAR_USAGE)?;
            let allow_unsigned = options.flag("--allow-unsigned")?;
            let format = output_format(&mut options, SIGN_NATIVE_JAR_USAGE)?;
            finish(options, SIGN_NATIVE_JAR_USAGE)?;

            let target = match (library, candidates, overlay, out) {
                (Some(library), None, Some(overlay), None) => SignNativeJarTarget::Overlay {
                    input: OverlayInput::Library(library),
                    overlay,
                    cache_dir,
                },
                (None, Some(candidates), Some(overlay), None) => SignNativeJarTarget::Overlay {
                    input: OverlayInput::Candidates(candidates),
                    overlay,
                    cache_dir,
                },
                (Some(library), None, None, Some(out)) => {
                    if cache_dir.is_some() {
                        bail!("--cache-dir requires --overlay and cannot be combined with --out\n{SIGN_NATIVE_JAR_USAGE}");
                    }
                    SignNativeJarTarget::SignedJar { library, out }
                }
                (None, Some(_), None, Some(_)) => {
                    bail!("--candidates requires --overlay and cannot be combined with --out\n{SIGN_NATIVE_JAR_USAGE}")
                }
                (Some(_), Some(_), _, _) => {
                    bail!("--library and --candidates are mutually exclusive\n{SIGN_NATIVE_JAR_USAGE}")
                }
                (None, None, _, _) => bail!("--library or --candidates is required\n{SIGN_NATIVE_JAR_USAGE}"),
                (_, _, Some(_), Some(_)) => bail!("--overlay and --out are mutually exclusive\n{SIGN_NATIVE_JAR_USAGE}"),
                (_, _, None, None) => bail!("--overlay or --out is required\n{SIGN_NATIVE_JAR_USAGE}"),
            };
            let request = SignNativeJarRequest {
                target,
                client,
                options: sign_options,
                credentials,
                signed_files,
                kinds,
                verify_signed: !allow_unsigned,
            };
            finish_primitive("sign-native-jar", format, primitives::sign_native_jar(&request), output)
        }
        "sign-uninstaller" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{SIGN_UNINSTALLER_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let target = required(&mut options, "--target", SIGN_UNINSTALLER_USAGE)?;
            let copy_out = required(&mut options, "--copy-out", SIGN_UNINSTALLER_USAGE)?;
            let work_dir = required(&mut options, "--work-dir", SIGN_UNINSTALLER_USAGE)?;
            let client = required(&mut options, "--sign-client", SIGN_UNINSTALLER_USAGE)?;
            let sign_options_file = optional_path(&mut options, "--sign-options", SIGN_UNINSTALLER_USAGE)?;
            let content_type = optional_string(&mut options, "--content-type", SIGN_UNINSTALLER_USAGE)?;
            let raw_extensions = options
                .take_all("--extension")
                .map_err(|error| anyhow!("{error:#}\n{SIGN_UNINSTALLER_USAGE}"))?;
            let credentials = optional_path(&mut options, "--sign-credentials", SIGN_UNINSTALLER_USAGE)?;
            let format = output_format(&mut options, SIGN_UNINSTALLER_USAGE)?;
            finish(options, SIGN_UNINSTALLER_USAGE)?;

            let sign_options = match (sign_options_file, content_type) {
                (Some(path), None) => {
                    if !raw_extensions.is_empty() {
                        bail!("--sign-options cannot be combined with --extension\n{SIGN_UNINSTALLER_USAGE}");
                    }
                    SignUninstallerOptions::File(path)
                }
                (None, Some(content_type)) => {
                    let extensions = raw_extensions
                        .iter()
                        .map(|raw| ClientOptions::parse_extension(raw))
                        .collect::<Result<Vec<_>>>()
                        .map_err(|error| anyhow!("{error:#}\n{SIGN_UNINSTALLER_USAGE}"))?;
                    SignUninstallerOptions::Inline { content_type, extensions }
                }
                (Some(_), Some(_)) => {
                    bail!("--sign-options and --content-type are mutually exclusive\n{SIGN_UNINSTALLER_USAGE}")
                }
                (None, None) => bail!("--sign-options or --content-type is required\n{SIGN_UNINSTALLER_USAGE}"),
            };

            let request = SignUninstallerCommandRequest {
                target,
                copy_out,
                work_dir,
                client,
                options: sign_options,
                credentials,
            };
            finish_primitive("sign-uninstaller", format, primitives::sign_uninstaller(&request), output)
        }
        "plugin-versions" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{PLUGIN_VERSIONS_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let request = plugin_versions::Request {
                layout: required(&mut options, "--layout", PLUGIN_VERSIONS_USAGE)?,
                content: required(&mut options, "--content", PLUGIN_VERSIONS_USAGE)?,
                plugin_stamps: required(&mut options, "--plugin-stamps", PLUGIN_VERSIONS_USAGE)?,
                build_number: build_number_from_file(&mut options, PLUGIN_VERSIONS_USAGE)?,
                compatible_build_range: compatible_build_range(&mut options, PLUGIN_VERSIONS_USAGE)?,
            };
            let out = optional_path(&mut options, "--out", PLUGIN_VERSIONS_USAGE)?;
            let format = output_format(&mut options, PLUGIN_VERSIONS_USAGE)?;
            finish(options, PLUGIN_VERSIONS_USAGE)?;
            finish_check(
                "plugin-versions",
                format,
                out.as_deref(),
                plugin_versions::check(&request),
                |error| {
                    error
                        .downcast_ref::<plugin_versions::Problems>()
                        .map_or_default(|problems| problems.lines().to_vec())
                },
                output,
            )
        }
        "searchable-options" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{SEARCHABLE_OPTIONS_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let spec = required(&mut options, "--spec", SEARCHABLE_OPTIONS_USAGE)?;
            let format = output_format(&mut options, SEARCHABLE_OPTIONS_USAGE)?;
            finish(options, SEARCHABLE_OPTIONS_USAGE)?;
            finish_primitive("searchable-options", format, searchable_options::run_spec(&spec), output)
        }
        "installer-jars" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{INSTALLER_JARS_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let options_dir = optional_path(&mut options, "--options", INSTALLER_JARS_USAGE)?;
            let layout = required(&mut options, "--layout", INSTALLER_JARS_USAGE)?;
            let application_info_module = required_string(&mut options, "--application-info-module", INSTALLER_JARS_USAGE)?;
            let home_dir = optional_path(&mut options, "--home", INSTALLER_JARS_USAGE)?;
            let home_spec = optional_path(&mut options, "--home-spec", INSTALLER_JARS_USAGE)?;
            let bases: Vec<PathBuf> = options
                .take_all("--base")
                .map_err(|error| anyhow!("{error:#}\n{INSTALLER_JARS_USAGE}"))?
                .into_iter()
                .map(PathBuf::from)
                .collect();
            let plugin_stamps = required(&mut options, "--plugin-stamps", INSTALLER_JARS_USAGE)?;
            let build_number = build_number_from_file(&mut options, INSTALLER_JARS_USAGE)?;
            let compatible_build_range = compatible_build_range(&mut options, INSTALLER_JARS_USAGE)?;
            let out = required(&mut options, "--out", INSTALLER_JARS_USAGE)?;
            let format = output_format(&mut options, INSTALLER_JARS_USAGE)?;
            finish(options, INSTALLER_JARS_USAGE)?;
            let home = match (home_dir, home_spec) {
                (Some(dir), None) => installer_jars::HomeInput::Directory(dir),
                (None, Some(spec)) => installer_jars::HomeInput::Spec(spec),
                (Some(_), Some(_)) => bail!("--home and --home-spec are mutually exclusive\n{INSTALLER_JARS_USAGE}"),
                (None, None) => bail!("--home or --home-spec is required\n{INSTALLER_JARS_USAGE}"),
            };
            let request = installer_jars::Request {
                options: options_dir,
                layout,
                application_info_module,
                home,
                bases,
                plugin_stamps,
                build_number,
                compatible_build_range,
                out,
            };
            finish_primitive("installer-jars", format, installer_jars::run(&request), output)
        }
        "tar-gz" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{TAR_GZ_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let out = required(&mut options, "--out", TAR_GZ_USAGE)?;
            let root = required_string(&mut options, "--root", TAR_GZ_USAGE)?;
            let dirs = required_paths(&mut options, "--dir", TAR_GZ_USAGE)?;
            let executable_globs = options
                .take_all("--exec-glob")
                .map_err(|error| anyhow!("{error:#}\n{TAR_GZ_USAGE}"))?;
            let mtime = required_u64(&mut options, "--mtime", TAR_GZ_USAGE)?;
            let format = output_format(&mut options, TAR_GZ_USAGE)?;
            finish(options, TAR_GZ_USAGE)?;
            finish_primitive(
                "tar-gz",
                format,
                primitives::write_tar_gz(&dirs, &root, &executable_globs, mtime, &out),
                output,
            )
        }
        "zip-dir" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{ZIP_DIR_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let out = required(&mut options, "--out", ZIP_DIR_USAGE)?;
            let spec = optional_path(&mut options, "--spec", ZIP_DIR_USAGE)?;
            let root = optional_string(&mut options, "--root", ZIP_DIR_USAGE)?;
            let raw_dirs = options.take_all("--dir").map_err(|error| anyhow!("{error:#}\n{ZIP_DIR_USAGE}"))?;
            let store = options.flag("--store")?;
            let compression_level_raw = optional_string(&mut options, "--compression-level", ZIP_DIR_USAGE)?;
            let mtime = optional_u64(&mut options, "--mtime", ZIP_DIR_USAGE)?.unwrap_or(0);
            let format = output_format(&mut options, ZIP_DIR_USAGE)?;
            finish(options, ZIP_DIR_USAGE)?;

            let compression_level: u32 = match (store, compression_level_raw) {
                (true, Some(_)) => bail!("--store and --compression-level are mutually exclusive\n{ZIP_DIR_USAGE}"),
                (true, None) => 0,
                (false, Some(raw)) => {
                    let parsed: u32 = raw
                        .parse()
                        .with_context(|| format!("--compression-level={raw:?} is not an integer between 0 and 9\n{ZIP_DIR_USAGE}"))?;
                    if parsed > 9 {
                        bail!("--compression-level={parsed} must be between 0 and 9\n{ZIP_DIR_USAGE}");
                    }
                    parsed
                }
                (false, None) => 6,
            };

            if let Some(spec_path) = spec {
                if !raw_dirs.is_empty() || root.is_some() {
                    bail!("--spec cannot be combined with --dir or --root\n{ZIP_DIR_USAGE}");
                }
                return finish_primitive(
                    "zip-dir",
                    format,
                    primitives::write_zip_spec(&spec_path, compression_level, mtime, &out),
                    output,
                );
            }

            if raw_dirs.is_empty() {
                bail!("at least one --dir (or --spec) is required\n{ZIP_DIR_USAGE}");
            }
            let mut dirs = Vec::with_capacity(raw_dirs.len());
            for value in raw_dirs {
                if value.is_empty() {
                    bail!("--dir must not be empty\n{ZIP_DIR_USAGE}");
                }
                dirs.push(PathBuf::from(value));
            }
            finish_primitive(
                "zip-dir",
                format,
                primitives::write_zip_dir(&dirs, root.as_deref().unwrap_or(""), compression_level, mtime, &out),
                output,
            )
        }
        "nsis" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{NSIS_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let dirs = required_paths(&mut options, "--dir", NSIS_USAGE)?;
            let nsis_dir = required(&mut options, "--nsis-dir", NSIS_USAGE)?;
            let nsis_conf_dir = required(&mut options, "--nsis-conf-dir", NSIS_USAGE)?;
            let community_dir = optional_path(&mut options, "--community-dir", NSIS_USAGE)?;
            let images = required_paths(&mut options, "--image", NSIS_USAGE)?;
            let custom_nsi_files: Vec<PathBuf> = options
                .take_all("--custom-nsi")
                .map_err(|error| anyhow!("{error:#}\n{NSIS_USAGE}"))?
                .into_iter()
                .map(PathBuf::from)
                .collect();
            let application_info = optional_path(&mut options, "--application-info", NSIS_USAGE)?;
            let manufacturer = optional_string(&mut options, "--manufacturer", NSIS_USAGE)?;
            let major_version = optional_string(&mut options, "--major-version", NSIS_USAGE)?;
            let minor_version = optional_string(&mut options, "--minor-version", NSIS_USAGE)?;
            let product_version = optional_string(&mut options, "--product-version", NSIS_USAGE)?;
            let is_eap = options.flag("--is-eap")?;
            let build_number = optional_string(&mut options, "--build-number", NSIS_USAGE)?;
            let build_number_file = optional_path(&mut options, "--build-number-file", NSIS_USAGE)?;
            let mtime = required_u64(&mut options, "--mtime", NSIS_USAGE)?;
            let arch_raw = required_string(&mut options, "--arch", NSIS_USAGE)?;
            let base_file_name = required_string(&mut options, "--base-file-name", NSIS_USAGE)?;
            let product_code = required_string(&mut options, "--product-code", NSIS_USAGE)?;
            let associate_ipr = options.flag("--associate-ipr")?;
            let file_associations = options
                .take_all("--file-association")
                .map_err(|error| anyhow!("{error:#}\n{NSIS_USAGE}"))?;
            let full_name = optional_string(&mut options, "--full-name", NSIS_USAGE)?;
            let alternative_full_name = optional_string(&mut options, "--alternative-full-name", NSIS_USAGE)?;
            let uninstall_feedback_url = optional_string(&mut options, "--uninstall-feedback-url", NSIS_USAGE)?;
            let install_dir_name_override = optional_string(&mut options, "--install-dir-name", NSIS_USAGE)?;
            let system_selector_override = optional_string(&mut options, "--system-selector", NSIS_USAGE)?;
            let excluded_runtime_paths = options
                .take_all("--exclude-runtime")
                .map_err(|error| anyhow!("{error:#}\n{NSIS_USAGE}"))?;
            let log_dir = optional_path(&mut options, "--log-dir", NSIS_USAGE)?;
            let out = required(&mut options, "--out", NSIS_USAGE)?;
            let uninstaller_out = optional_path(&mut options, "--uninstaller-out", NSIS_USAGE)?;
            let uninstaller_sign_client = optional_path(&mut options, "--uninstaller-sign-client", NSIS_USAGE)?;
            let sign_options_file = optional_path(&mut options, "--sign-options", NSIS_USAGE)?;
            let content_type = optional_string(&mut options, "--content-type", NSIS_USAGE)?;
            let raw_extensions = options
                .take_all("--extension")
                .map_err(|error| anyhow!("{error:#}\n{NSIS_USAGE}"))?;
            let sign_credentials = optional_path(&mut options, "--sign-credentials", NSIS_USAGE)?;
            let format = output_format(&mut options, NSIS_USAGE)?;
            finish(options, NSIS_USAGE)?;

            let arch = WindowsArch::parse(&arch_raw).map_err(|error| anyhow!("{error:#}\n{NSIS_USAGE}"))?;
            let (app_info, full_name_override) = if let Some(path) = application_info {
                if manufacturer.is_some() || major_version.is_some() || minor_version.is_some() || product_version.is_some() || is_eap {
                    bail!(
                        "--application-info cannot be combined with --manufacturer, --major-version, --minor-version, --product-version, or --is-eap\n{NSIS_USAGE}"
                    );
                }
                (NsisAppInfoSource::XmlFile(path), full_name)
            } else {
                let Some(short_company_name) = manufacturer else {
                    bail!("--application-info or --manufacturer is required\n{NSIS_USAGE}");
                };
                let Some(full_product_name) = full_name else {
                    bail!("--full-name is required when --application-info is omitted\n{NSIS_USAGE}");
                };
                let Some(major) = major_version else {
                    bail!("--major-version is required when --application-info is omitted\n{NSIS_USAGE}");
                };
                let Some(minor) = minor_version else {
                    bail!("--minor-version is required when --application-info is omitted\n{NSIS_USAGE}");
                };
                let version = product_version.unwrap_or_else(|| format!("{major}.{minor}"));
                (
                    NsisAppInfoSource::Explicit {
                        short_company_name,
                        full_product_name,
                        major_version: major,
                        minor_version: minor,
                        version,
                        is_eap,
                    },
                    None,
                )
            };

            let build_number = match (build_number, build_number_file) {
                (Some(value), None) => BuildNumberSource::Value(value),
                (None, Some(path)) => BuildNumberSource::File(path),
                (Some(_), Some(_)) => bail!("--build-number and --build-number-file are mutually exclusive\n{NSIS_USAGE}"),
                (None, None) => bail!("--build-number or --build-number-file is required\n{NSIS_USAGE}"),
            };

            let uninstaller_signing = if let Some(client) = uninstaller_sign_client {
                if uninstaller_out.is_none() {
                    bail!("--uninstaller-sign-client requires --uninstaller-out\n{NSIS_USAGE}");
                }
                let sign_options = match (sign_options_file, content_type) {
                    (Some(path), None) => {
                        if !raw_extensions.is_empty() {
                            bail!("--sign-options cannot be combined with --extension\n{NSIS_USAGE}");
                        }
                        SignUninstallerOptions::File(path)
                    }
                    (None, Some(content_type)) => {
                        let extensions = raw_extensions
                            .iter()
                            .map(|raw| ClientOptions::parse_extension(raw))
                            .collect::<Result<Vec<_>>>()
                            .map_err(|error| anyhow!("{error:#}\n{NSIS_USAGE}"))?;
                        SignUninstallerOptions::Inline { content_type, extensions }
                    }
                    (Some(_), Some(_)) => bail!("--sign-options and --content-type are mutually exclusive\n{NSIS_USAGE}"),
                    (None, None) => {
                        bail!("--uninstaller-sign-client requires --sign-options or --content-type\n{NSIS_USAGE}")
                    }
                };
                Some(NsisUninstallerSigningRequest {
                    client,
                    options: sign_options,
                    credentials: sign_credentials,
                })
            } else {
                if sign_options_file.is_some() || content_type.is_some() || !raw_extensions.is_empty() || sign_credentials.is_some() {
                    bail!(
                        "--sign-options, --content-type, --extension, and --sign-credentials require --uninstaller-sign-client\n{NSIS_USAGE}"
                    );
                }
                None
            };

            let request = NsisCommandRequest {
                dirs,
                nsis_dir,
                nsis_conf_dir,
                community_dir,
                images,
                custom_nsi_files,
                app_info,
                build_number,
                mtime,
                arch,
                base_file_name,
                product_code,
                associate_ipr,
                file_associations,
                full_name_override,
                alternative_full_name,
                uninstall_feedback_url,
                install_dir_name_override,
                system_selector_override,
                excluded_runtime_paths,
                log_dir,
                out,
                uninstaller_out,
                uninstaller_signing,
            };
            finish_primitive("nsis", format, primitives::build_nsis(&request), output)
        }
        "check-nsis-zip" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{CHECK_NSIS_ZIP_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let exe = required(&mut options, "--exe", CHECK_NSIS_ZIP_USAGE)?;
            let zip = required(&mut options, "--zip", CHECK_NSIS_ZIP_USAGE)?;
            let out = optional_path(&mut options, "--out", CHECK_NSIS_ZIP_USAGE)?;
            let format = output_format(&mut options, CHECK_NSIS_ZIP_USAGE)?;
            finish(options, CHECK_NSIS_ZIP_USAGE)?;
            let result = primitives::check_nsis_zip(&exe, &zip).and_then(|summary| {
                write_out(out.as_deref())?;
                Ok(summary)
            });
            finish_primitive("check-nsis-zip", format, result, output)
        }
        "extract-plugin-descriptor" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{EXTRACT_PLUGIN_DESCRIPTOR_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let jars = required_paths(&mut options, "--jar", EXTRACT_PLUGIN_DESCRIPTOR_USAGE)?;
            let out = required(&mut options, "--out", EXTRACT_PLUGIN_DESCRIPTOR_USAGE)?;
            let format = output_format(&mut options, EXTRACT_PLUGIN_DESCRIPTOR_USAGE)?;
            finish(options, EXTRACT_PLUGIN_DESCRIPTOR_USAGE)?;
            finish_primitive(
                "extract-plugin-descriptor",
                format,
                primitives::extract_plugin_descriptor(&jars, &out),
                output,
            )
        }
        "filter-builtin-modules" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{FILTER_BUILTIN_MODULES_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let input = required(&mut options, "--in", FILTER_BUILTIN_MODULES_USAGE)?;
            let out = required(&mut options, "--out", FILTER_BUILTIN_MODULES_USAGE)?;
            let allowed_plugin_aliases = options
                .take_all("--allow-plugin-alias")
                .map_err(|error| anyhow!("{error:#}\n{FILTER_BUILTIN_MODULES_USAGE}"))?;
            let clear_file_extensions = options.flag("--clear-file-extensions")?;
            let format = output_format(&mut options, FILTER_BUILTIN_MODULES_USAGE)?;
            finish(options, FILTER_BUILTIN_MODULES_USAGE)?;
            finish_primitive(
                "filter-builtin-modules",
                format,
                primitives::filter_builtin_modules(&input, &out, &allowed_plugin_aliases, clear_file_extensions),
                output,
            )
        }
        "jar-checksums" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{JAR_CHECKSUMS_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let layout = required(&mut options, "--layout", JAR_CHECKSUMS_USAGE)?;
            let content = required(&mut options, "--content", JAR_CHECKSUMS_USAGE)?;
            let out = required(&mut options, "--out", JAR_CHECKSUMS_USAGE)?;
            let format = output_format(&mut options, JAR_CHECKSUMS_USAGE)?;
            finish(options, JAR_CHECKSUMS_USAGE)?;
            #[derive(Serialize)]
            #[serde(rename_all = "camelCase")]
            struct JarChecksumsSummary {
                jars: usize,
            }
            finish_primitive(
                "jar-checksums",
                format,
                jar_checksums::write(&layout, &content, &out).map(|jars| JarChecksumsSummary { jars }),
                output,
            )
        }
        "check-archive" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{CHECK_ARCHIVE_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let archive = required(&mut options, "--archive", CHECK_ARCHIVE_USAGE)?;
            let root = options
                .take("--root")
                .map_err(|error| anyhow!("{error:#}\n{CHECK_ARCHIVE_USAGE}"))?
                .unwrap_or_default();
            let product_info_path = optional_string(&mut options, "--product-info-path", CHECK_ARCHIVE_USAGE)?;
            let is_language_server = options.flag("--is-language-server")?;
            let exec_globs = options
                .take_all("--exec-glob")
                .map_err(|error| anyhow!("{error:#}\n{CHECK_ARCHIVE_USAGE}"))?;
            let format = output_format(&mut options, CHECK_ARCHIVE_USAGE)?;
            finish(options, CHECK_ARCHIVE_USAGE)?;
            let result = check_archive::check(&CheckArchiveRequest {
                archive,
                root,
                product_info_path,
                is_language_server,
                exec_globs,
            });
            finish_primitive_with_problems(
                "check-archive",
                format,
                result,
                |error| {
                    error
                        .downcast_ref::<check_archive::Problems>()
                        .map_or_default(|problems| problems.lines().to_vec())
                },
                output,
            )
        }
        "unzip" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{UNZIP_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let archive = required(&mut options, "--archive", UNZIP_USAGE)?;
            let out = required(&mut options, "--out", UNZIP_USAGE)?;
            let strip_prefix = options
                .take("--strip-prefix")
                .map_err(|error| anyhow!("{error:#}\n{UNZIP_USAGE}"))?
                .unwrap_or_default();
            let format = output_format(&mut options, UNZIP_USAGE)?;
            finish(options, UNZIP_USAGE)?;
            finish_primitive(
                "unzip",
                format,
                primitives::extract_zip_archive(&archive, &out, &strip_prefix),
                output,
            )
        }
        "untar" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{UNTAR_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let archive = required(&mut options, "--archive", UNTAR_USAGE)?;
            let out = required(&mut options, "--out", UNTAR_USAGE)?;
            let strip_prefix = optional_string(&mut options, "--strip-prefix", UNTAR_USAGE)?;
            let strip_components = optional_u64(&mut options, "--strip-components", UNTAR_USAGE)?;
            let format = output_format(&mut options, UNTAR_USAGE)?;
            finish(options, UNTAR_USAGE)?;
            let strip = match (strip_prefix, strip_components) {
                (Some(_), Some(_)) => bail!("--strip-prefix and --strip-components are mutually exclusive\n{UNTAR_USAGE}"),
                (Some(prefix), None) => StripPath::Prefix(prefix),
                (None, Some(count)) => StripPath::Components(
                    usize::try_from(count).with_context(|| format!("--strip-components={count} is too large\n{UNTAR_USAGE}"))?,
                ),
                (None, None) => StripPath::None,
            };
            finish_primitive("untar", format, primitives::extract_tar_gz_archive(&archive, &out, strip), output)
        }
        "sign-home" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{SIGN_HOME_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let dirs = required_paths(&mut options, "--dir", SIGN_HOME_USAGE)?;
            let kinds = match required_string(&mut options, "--kinds", SIGN_HOME_USAGE)?.as_str() {
                "mac" => KindFilter::Mac,
                "windows" => KindFilter::Windows,
                other => bail!("unsupported --kinds value {other:?}; expected \"mac\" or \"windows\"\n{SIGN_HOME_USAGE}"),
            };
            let raw_force_paths = options
                .take_all("--force-path")
                .map_err(|error| anyhow!("{error:#}\n{SIGN_HOME_USAGE}"))?;
            let mut force_paths = Vec::with_capacity(raw_force_paths.len());
            for value in raw_force_paths {
                if value.is_empty() {
                    bail!("--force-path must not be empty\n{SIGN_HOME_USAGE}");
                }
                force_paths.push(PathBuf::from(value));
            }
            let mtime = optional_u64(&mut options, "--mtime", SIGN_HOME_USAGE)?;
            let client = required(&mut options, "--sign-client", SIGN_HOME_USAGE)?;
            let sign_options = required(&mut options, "--sign-options", SIGN_HOME_USAGE)?;
            let credentials = required(&mut options, "--sign-credentials", SIGN_HOME_USAGE)?;
            let cache_dir = optional_path(&mut options, "--cache-dir", SIGN_HOME_USAGE)?;
            let allow_unsigned = options.flag("--allow-unsigned")?;
            let format = output_format(&mut options, SIGN_HOME_USAGE)?;
            finish(options, SIGN_HOME_USAGE)?;

            let request = SignHomeRequest {
                dirs,
                kinds,
                force_paths,
                mtime,
                client,
                options: sign_options,
                credentials,
                cache_dir,
                verify_signed: !allow_unsigned,
            };
            finish_primitive("sign-home", format, primitives::sign_home(&request), output)
        }
        "cross-platform-zip" => {
            let mut options = cli::parse(arguments)?;
            if options.flag("--help")? {
                writeln!(output, "{CROSS_PLATFORM_ZIP_USAGE}")?;
                return Ok(Outcome::Passed);
            }
            let spec = required(&mut options, "--spec", CROSS_PLATFORM_ZIP_USAGE)?;
            let out = required(&mut options, "--out", CROSS_PLATFORM_ZIP_USAGE)?;
            let format = output_format(&mut options, CROSS_PLATFORM_ZIP_USAGE)?;
            finish(options, CROSS_PLATFORM_ZIP_USAGE)?;
            finish_primitive(
                "cross-platform-zip",
                format,
                cross_platform_zip::write_cross_platform_zip_from_spec(&spec, &out),
                output,
            )
        }
        _ => bail!("unknown command '{command}'\n{USAGE}"),
    }
}

fn finish_check(
    command: &str,
    format: OutputFormat,
    out: Option<&Path>,
    result: Result<()>,
    problems: fn(&anyhow::Error) -> Vec<String>,
    output: &mut dyn Write,
) -> Result<Outcome> {
    match format {
        OutputFormat::Text => {
            result?;
            write_out(out)?;
            Ok(Outcome::Passed)
        }
        OutputFormat::Json => match result {
            Ok(()) => {
                write_out(out)?;
                write_report(
                    output,
                    &Report {
                        ok: true,
                        command,
                        error: None,
                        problems: Vec::new(),
                    },
                )?;
                Ok(Outcome::Passed)
            }
            Err(error) => {
                write_report(
                    output,
                    &Report {
                        ok: false,
                        command,
                        error: Some(format!("{error:#}")),
                        problems: problems(&error),
                    },
                )?;
                Ok(Outcome::Failed)
            }
        },
    }
}

fn write_out(out: Option<&Path>) -> Result<()> {
    if let Some(path) = out {
        fs::write(path, "").with_context(|| format!("cannot write {}", path.display()))?;
    }
    Ok(())
}

fn write_report<T: Serialize>(output: &mut dyn Write, report: &T) -> Result<()> {
    serde_json::to_writer(&mut *output, report).context("cannot encode JSON report")?;
    writeln!(output).context("cannot write JSON report")?;
    Ok(())
}

fn finish_primitive<T: Serialize>(command: &str, format: OutputFormat, result: Result<T>, output: &mut dyn Write) -> Result<Outcome> {
    finish_primitive_with_problems(command, format, result, |_| Vec::new(), output)
}

fn finish_primitive_with_problems<T: Serialize>(
    command: &str,
    format: OutputFormat,
    result: Result<T>,
    problems: fn(&anyhow::Error) -> Vec<String>,
    output: &mut dyn Write,
) -> Result<Outcome> {
    match format {
        OutputFormat::Text => {
            result?;
            Ok(Outcome::Passed)
        }
        OutputFormat::Json => match result {
            Ok(payload) => {
                write_report(
                    output,
                    &SuccessReport {
                        ok: true,
                        command,
                        payload,
                    },
                )?;
                Ok(Outcome::Passed)
            }
            Err(error) => {
                write_report(
                    output,
                    &Report {
                        ok: false,
                        command,
                        error: Some(format!("{error:#}")),
                        problems: problems(&error),
                    },
                )?;
                Ok(Outcome::Failed)
            }
        },
    }
}

fn required(options: &mut cli::Options, name: &str, usage: &str) -> Result<PathBuf> {
    Ok(PathBuf::from(required_string(options, name, usage)?))
}

fn required_string(options: &mut cli::Options, name: &str, usage: &str) -> Result<String> {
    let value = options.require(name).map_err(|error| anyhow!("{error:#}\n{usage}"))?;
    if value.is_empty() {
        bail!("{name} must not be empty\n{usage}");
    }
    Ok(value)
}

fn optional_string(options: &mut cli::Options, name: &str, usage: &str) -> Result<Option<String>> {
    match options.take(name).map_err(|error| anyhow!("{error:#}\n{usage}"))? {
        None => Ok(None),
        Some(value) if value.is_empty() => bail!("{name} must not be empty\n{usage}"),
        Some(value) => Ok(Some(value)),
    }
}

fn optional_path(options: &mut cli::Options, name: &str, usage: &str) -> Result<Option<PathBuf>> {
    match options.take(name).map_err(|error| anyhow!("{error:#}\n{usage}"))? {
        None => Ok(None),
        Some(value) if value.is_empty() => bail!("{name} must not be empty\n{usage}"),
        Some(value) => Ok(Some(PathBuf::from(value))),
    }
}

fn required_paths(options: &mut cli::Options, name: &str, usage: &str) -> Result<Vec<PathBuf>> {
    let values = options.take_all(name).map_err(|error| anyhow!("{error:#}\n{usage}"))?;
    if values.is_empty() {
        bail!("at least one {name} is required\n{usage}");
    }
    let mut paths = Vec::with_capacity(values.len());
    for value in values {
        if value.is_empty() {
            bail!("{name} must not be empty\n{usage}");
        }
        paths.push(PathBuf::from(value));
    }
    Ok(paths)
}

fn required_u64(options: &mut cli::Options, name: &str, usage: &str) -> Result<u64> {
    let raw = required_string(options, name, usage)?;
    raw.parse::<u64>()
        .with_context(|| format!("{name}={raw:?} is not a non-negative integer\n{usage}"))
}

fn optional_u64(options: &mut cli::Options, name: &str, usage: &str) -> Result<Option<u64>> {
    let Some(raw) = optional_string(options, name, usage)? else {
        return Ok(None);
    };
    let parsed = raw
        .parse::<u64>()
        .with_context(|| format!("{name}={raw:?} is not a non-negative integer\n{usage}"))?;
    Ok(Some(parsed))
}

/// The build number in the file of `--build-number-file`.
fn build_number_from_file(options: &mut cli::Options, usage: &str) -> Result<String> {
    let file = required(options, "--build-number-file", usage)?;
    let text = fs::read_to_string(&file).with_context(|| format!("cannot read {}", file.display()))?;
    Ok(text.trim().to_owned())
}

fn compatible_build_range(options: &mut cli::Options, usage: &str) -> Result<CompatibleBuildRange> {
    let value = required_string(options, "--compatible-build-range", usage)?;
    CompatibleBuildRange::parse(&value).map_err(|error| anyhow!("{error:#}\n{usage}"))
}

fn kind_filter(options: &mut cli::Options, usage: &str) -> Result<KindFilter> {
    match options.take("--kinds").map_err(|error| anyhow!("{error:#}\n{usage}"))?.as_deref() {
        None | Some("all") => Ok(KindFilter::All),
        Some("mac") => Ok(KindFilter::Mac),
        Some("windows") => Ok(KindFilter::Windows),
        Some(other) => bail!("unsupported --kinds value {other:?}; expected \"all\", \"mac\", or \"windows\"\n{usage}"),
    }
}

fn output_format(options: &mut cli::Options, usage: &str) -> Result<OutputFormat> {
    match options.take("--format").map_err(|error| anyhow!("{error:#}\n{usage}"))?.as_deref() {
        None | Some("text") => Ok(OutputFormat::Text),
        Some("json") => Ok(OutputFormat::Json),
        Some(other) => bail!("unsupported --format value {other:?}; expected \"text\" or \"json\"\n{usage}"),
    }
}

enum CheckTarget {
    Dir(PathBuf),
    Layout(PathBuf),
}

fn check_target(options: &mut cli::Options, usage: &str) -> Result<CheckTarget> {
    let dir = optional_path(options, "--dir", usage)?;
    let layout = optional_path(options, "--layout", usage)?;
    match (dir, layout) {
        (Some(dir), None) => Ok(CheckTarget::Dir(dir)),
        (None, Some(layout)) => Ok(CheckTarget::Layout(layout)),
        (Some(_), Some(_)) => bail!("--dir and --layout are mutually exclusive\n{usage}"),
        (None, None) => bail!("--dir or --layout is required\n{usage}"),
    }
}

fn finish(options: cli::Options, usage: &str) -> Result<()> {
    options.finish().map_err(|error| anyhow!("{error:#}\n{usage}"))
}
