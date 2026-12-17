// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The keymap plugins of the published plugins: one zip per keymap group, with one jar of the keymap files. It is a port
//! of `buildKeymapPlugin` of the build scripts, with the same bytes.

use std::fs;
use std::path::Path;

use anyhow::{Context as _, Result, bail};
use flate2::Crc;
use jarpack::Writer;

/// The keymap groups of the keymap plugins. The first keymap of a group names its plugin.
pub const KEYMAP_GROUPS: [&[&str]; 6] = [
    &["Mac OS X", "Mac OS X 10.5+"],
    &["Default for GNOME"],
    &["Default for KDE"],
    &["Default for XWin"],
    &["Emacs"],
    &["Sublime Text", "Sublime Text (Mac OS X)"],
];

/// The path data of the plugin icon, which is the same in both colors.
const ICON_PATH: &str = "M0,0 L36,0 L36,26 L0,26 L0,0 Z M16,5 L20,5 L20,9 L16,9 L16,5 Z M22,5 L26,5 L26,9 L22,9 L22,5 Z \
M28,5 L32,5 L32,9 L28,9 L28,5 Z M28,11 L32,11 L32,15 L28,15 L28,11 Z M22,11 L26,11 L26,15 L22,15 L22,11 Z \
M10,11 L14,11 L14,15 L10,15 L10,11 Z M4,11 L8,11 L8,15 L4,15 L4,11 Z M4,5 L8,5 L8,9 L4,9 L4,5 Z \
M10,5 L14,5 L14,9 L10,9 L10,5 Z M16,11 L20,11 L20,15 L16,15 L16,11 Z M25,21 L11,21 L11,17 L25,17 L25,21 Z";

/// One keymap plugin: the file name of its zip, and its descriptor.
#[derive(Debug)]
pub(crate) struct KeymapPlugin {
    pub(crate) file_name: String,
    pub(crate) descriptor: String,
}

/// Writes the zip of each keymap plugin into `out`, which exists. `keymaps` holds `<keymap>.xml` of each keymap of
/// [`KEYMAP_GROUPS`]. `build_number` is the version of each plugin, and its part before the last dot is the since build.
pub(crate) fn write_keymap_plugins(keymaps: &Path, build_number: &str, out: &Path) -> Result<Vec<KeymapPlugin>> {
    let Some((since_build, _)) = build_number.rsplit_once('.') else {
        bail!("the build number {build_number} has no dot, and a keymap plugin needs the part before the last dot as its since build");
    };
    KEYMAP_GROUPS
        .iter()
        .map(|group| {
            let long_name = group[0].replace("Mac OS X", "macOS");
            let long_name = long_name.trim();
            let short_name = long_name.replace(' ', "");
            let descriptor = descriptor(long_name, &short_name.to_lowercase(), build_number, since_build, group);
            let jar = keymap_jar(&descriptor, group, keymaps)?;
            let file_name = format!("{short_name}Keymap.zip");
            let zip = out.join(&file_name);
            let entry = format!("{short_name}Keymap/lib/{short_name}Keymap.jar");
            fs::write(&zip, stored_zip(&entry, &jar)?).with_context(|| format!("cannot write {}", zip.display()))?;
            Ok(KeymapPlugin { file_name, descriptor })
        })
        .collect()
}

fn descriptor(name: &str, id: &str, version: &str, since_build: &str, keymaps: &[&str]) -> String {
    let keymaps: Vec<String> = keymaps
        .iter()
        .map(|keymap| format!("    <bundledKeymap file=\"{keymap}.xml\"/>"))
        .collect();
    format!(
        r#"<idea-plugin>
<name>{name} Keymap</name>
<id>com.intellij.plugins.{id}keymap</id>
<version>{version}</version>
<idea-version since-build="{since_build}"/>
<vendor>JetBrains</vendor>
<category>Keymap</category>
<description>
  {name} keymap for all IntelliJ-based IDEs.
  Use this plugin if {name} keymap is not pre-installed in your IDE.
</description>
<depends>com.intellij.modules.lang</depends>
<extensions defaultExtensionNs="com.intellij">
{}
</extensions>
</idea-plugin>"#,
        keymaps.join("\n")
    )
}

fn icon(fill: &str) -> String {
    format!(
        "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"40\" height=\"40\" viewBox=\"0 0 40 40\">\n  <path fill=\"{fill}\" \
         fill-rule=\"evenodd\" d=\"{ICON_PATH}\" transform=\"translate(2 7)\"/>\n</svg>\n"
    )
}

fn crc32(data: &[u8]) -> u32 {
    let mut crc = Crc::new();
    crc.update(data);
    crc.sum()
}

/// The jar of a keymap plugin: the descriptor, the two icons and the keymap files, in this order, with a package index.
fn keymap_jar(descriptor: &str, keymaps: &[&str], directory: &Path) -> Result<Vec<u8>> {
    let mut entries = vec![
        ("META-INF/plugin.xml".to_owned(), descriptor.as_bytes().to_vec()),
        ("META-INF/pluginIcon.svg".to_owned(), icon("#389FD6").into_bytes()),
        ("META-INF/pluginIcon_dark.svg".to_owned(), icon("#3592C4").into_bytes()),
    ];
    for keymap in keymaps {
        let file = directory.join(format!("{keymap}.xml"));
        let data = fs::read(&file).with_context(|| format!("cannot read the keymap {}", file.display()))?;
        entries.push((format!("keymaps/{keymap}.xml"), data));
    }
    let mut writer = Writer::new(Vec::new());
    for (name, data) in &entries {
        writer.add(name, data, crc32(data), true)?;
    }
    Ok(writer.close()?.0)
}

/// A zip of one STORED entry, with the zero version, flags and time of the Kotlin zip writer, and no package index.
///
/// It is written by hand, because the `zip` crate writes a version and a time, and the jar writer adds a package index.
fn stored_zip(name: &str, data: &[u8]) -> Result<Vec<u8>> {
    let size = u32::try_from(data.len()).with_context(|| format!("the entry {name} is larger than a zip of 4 GiB"))?;
    let name_length = u16::try_from(name.len()).with_context(|| format!("the entry name {name} is too long"))?;
    let crc = crc32(data);
    let mut out = Vec::with_capacity(data.len() + 2 * name.len() + 98);
    // The local header: the signature, ten zero bytes of the version, the flags, the method and the time, the sizes,
    // the name length, and no extra field.
    out.extend_from_slice(&0x0403_4b50_u32.to_le_bytes());
    out.extend_from_slice(&[0; 10]);
    out.extend_from_slice(&crc.to_le_bytes());
    out.extend_from_slice(&size.to_le_bytes());
    out.extend_from_slice(&size.to_le_bytes());
    out.extend_from_slice(&name_length.to_le_bytes());
    out.extend_from_slice(&[0; 2]);
    out.extend_from_slice(name.as_bytes());
    out.extend_from_slice(data);
    let central_offset = u32::try_from(out.len()).context("the keymap zip is larger than 4 GiB")?;
    // The central header: the signature, twelve zero bytes of the versions, the flags, the method and the time, the
    // sizes, the name length, sixteen zero bytes of the other fields and the offset 0, and the name.
    out.extend_from_slice(&0x0201_4b50_u32.to_le_bytes());
    out.extend_from_slice(&[0; 12]);
    out.extend_from_slice(&crc.to_le_bytes());
    out.extend_from_slice(&size.to_le_bytes());
    out.extend_from_slice(&size.to_le_bytes());
    out.extend_from_slice(&name_length.to_le_bytes());
    out.extend_from_slice(&[0; 16]);
    out.extend_from_slice(name.as_bytes());
    let central_size = u32::try_from(out.len()).context("the keymap zip is larger than 4 GiB")? - central_offset;
    // The end record of one entry, without a comment.
    out.extend_from_slice(&0x0605_4b50_u32.to_le_bytes());
    out.extend_from_slice(&[0, 0, 0, 0, 1, 0, 1, 0]);
    out.extend_from_slice(&central_size.to_le_bytes());
    out.extend_from_slice(&central_offset.to_le_bytes());
    out.extend_from_slice(&[0; 2]);
    Ok(out)
}

#[cfg(test)]
mod tests;
