// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use appinfo::{ApplicationInfo, Replacement};
use testkit::{read_bytes, read_text, require_error, testdata};

use super::{LauncherKind, LauncherProduct, icon_id, launcher_strings, patch_launcher, product_version, version_number};
use crate::run;

/// Set it to rewrite `template.exe` and `product.ico` of `testdata/windows-launcher` from [`template`] and [`icon_file`].
///
/// The expected launchers come from the launcher generator, never from this tool. After a rewrite of the inputs, run
/// the generator of `community/tools/launcher-generator` in `testdata/windows-launcher`:
///
/// ```sh
/// (cd community/tools/launcher-generator/src && javac -d /tmp/launcher-generator com/pme/*/*.java com/pme/exe/res/*.java com/pme/exe/res/*/*.java)
/// java -cp /tmp/launcher-generator com.pme.launcher.LauncherGeneratorMain template.exe resource.h gui.properties product.ico acme64.exe
/// java -cp /tmp/launcher-generator com.pme.launcher.LauncherGeneratorMain template.exe resource.h console.properties no-icon acme.exe
/// ```
///
/// `resource.h` is a copy of `community/native/XPlatLauncher/resources/windows/resource.h`.
const UPDATE_GOLDENS_ENV: &str = "PRODUCT_FILES_UPDATE_GOLDENS";

/// `IDI_WINLAUNCHER` of `community/native/XPlatLauncher/resources/windows/resource.h`.
const ICON_ID: u32 = 2000;

/// The file alignment, the section alignment and the virtual address of `.rsrc` of [`template`].
const FILE_ALIGNMENT: usize = 0x200;
const SECTION_ALIGNMENT: u32 = 0x1000;
const RESOURCES_ADDRESS: u32 = 0x2000;

/// The language of every resource of [`template`].
const LANGUAGE: u32 = 0x409;

fn put_u16(bytes: &mut [u8], offset: usize, value: u16) {
    bytes[offset..offset + 2].copy_from_slice(&value.to_le_bytes());
}

fn put_u32(bytes: &mut [u8], offset: usize, value: u32) {
    bytes[offset..offset + 4].copy_from_slice(&value.to_le_bytes());
}

fn u32_of(value: usize) -> u32 {
    u32::try_from(value).unwrap()
}

fn u16_of(value: usize) -> u16 {
    u16::try_from(value).unwrap()
}

/// Deterministic bytes that differ from image to image.
fn pattern(seed: usize, length: usize) -> Vec<u8> {
    (0..length).map(|index| u8::try_from((index * 7 + seed) % 251).unwrap()).collect()
}

fn align4(bytes: &mut Vec<u8>) {
    bytes.resize(bytes.len().next_multiple_of(4), 0);
}

fn utf16z(text: &str) -> Vec<u8> {
    text.encode_utf16().chain([0]).flat_map(u16::to_le_bytes).collect()
}

/// A node of a version info in the format of the resource compiler: the header, the value, then each child after a
/// padding. `wLength` ends at the last byte of the node, without a trailing padding.
fn version_node(key: &str, value_length: u16, kind: u16, value: &[u8], children: &[Vec<u8>]) -> Vec<u8> {
    let mut bytes = vec![0, 0];
    bytes.extend_from_slice(&value_length.to_le_bytes());
    bytes.extend_from_slice(&kind.to_le_bytes());
    bytes.extend_from_slice(&utf16z(key));
    align4(&mut bytes);
    bytes.extend_from_slice(value);
    for child in children {
        align4(&mut bytes);
        bytes.extend_from_slice(child);
    }
    let length = u16_of(bytes.len());
    put_u16(&mut bytes, 0, length);
    bytes
}

fn version_string(key: &str, value: &str) -> Vec<u8> {
    version_node(key, u16_of(value.encode_utf16().count() + 1), 1, &utf16z(value), &[])
}

/// The version info of [`template`], in the format of the resource compiler.
fn template_version_info() -> Vec<u8> {
    let mut fixed = vec![0; 52];
    put_u32(&mut fixed, 0, 0xFEEF_04BD);
    put_u32(&mut fixed, 4, 0x0001_0000);
    put_u32(&mut fixed, 8, 0x0001_0000);
    put_u32(&mut fixed, 16, 0x0001_0000);
    let strings: Vec<Vec<u8>> = [
        ("CompanyName", "Old Company"),
        ("FileDescription", "Old Launcher"),
        ("FileVersion", "1.0.0"),
        ("InternalName", "WinLauncher"),
        ("LegalCopyright", "Copyright 2000-2025 Old Company"),
        ("OriginalFilename", "WinLauncher.exe"),
        ("ProductName", "Old"),
        ("ProductVersion", "1.0.0"),
    ]
    .iter()
    .map(|(key, value)| version_string(key, value))
    .collect();
    let table = version_node("040904b0", 0, 1, &[], &strings);
    let string_file_info = version_node("StringFileInfo", 0, 1, &[], &[table]);
    let var = version_node("Translation", 4, 0, &0x04B0_0409u32.to_le_bytes(), &[]);
    let var_file_info = version_node("VarFileInfo", 0, 1, &[], &[var]);
    version_node("VS_VERSION_INFO", 52, 0, &fixed, &[string_file_info, var_file_info])
}

/// The string table of block 1 of [`template`]: 16 strings, two of them not empty, then two bytes that the generator
/// drops.
fn template_string_table() -> Vec<u8> {
    let mut bytes = Vec::new();
    for index in 0..16 {
        let text = match index {
            0 => "Old",
            5 => "Five",
            _ => "",
        };
        bytes.extend_from_slice(&u16_of(text.encode_utf16().count()).to_le_bytes());
        bytes.extend(text.encode_utf16().flat_map(u16::to_le_bytes));
    }
    bytes.extend_from_slice(&[0, 0]);
    bytes
}

/// The icon image of [`template`] and its group icon.
fn template_icon() -> (Vec<u8>, Vec<u8>) {
    let image = pattern(1, 0xB00);
    let mut group = vec![0, 0, 1, 0, 1, 0, 16, 16, 0, 0, 1, 0, 32, 0, 0, 0, 0, 0, 1, 0];
    put_u32(&mut group, 14, u32_of(image.len()));
    (image, group)
}

/// The `.rsrc` section of [`template`], before its padding.
///
/// The generator reads the directories in its own level order, so the template states them in that order: the root,
/// the type directories, the resource directories and the data entries. The data has another order, so the generator
/// sorts its level by the offset.
fn template_resources() -> Vec<u8> {
    let (icon, group) = template_icon();
    // The types in the order of the root, each with one resource of one language.
    let types: [(u32, u32); 4] = [(3, 1), (6, 1), (14, ICON_ID), (16, 1)];
    // The data of each type, in the order of the section: the version info first, the icon image last.
    let data: [Vec<u8>; 4] = [icon, template_string_table(), group, template_version_info()];
    let data_order = [3, 1, 2, 0];

    let root_size = 16 + 8 * types.len();
    let type_directories = root_size;
    let resource_directories = type_directories + 24 * types.len();
    let data_entries = resource_directories + 24 * types.len();
    let mut data_offsets = [0; 4];
    let mut offset = data_entries + 16 * types.len();
    for index in data_order {
        data_offsets[index] = offset;
        offset = (offset + data[index].len()).next_multiple_of(8);
    }
    let mut bytes = vec![0; offset];
    let directory = |bytes: &mut Vec<u8>, at: usize, id: u32, target: u32| {
        put_u32(bytes, at + 4, 0x1234_5678);
        put_u16(bytes, at + 14, 1);
        put_u32(bytes, at + 16, id);
        put_u32(bytes, at + 20, target);
    };
    put_u32(&mut bytes, 4, 0x1234_5678);
    put_u16(&mut bytes, 14, u16_of(types.len()));
    for (index, (kind, id)) in types.iter().enumerate() {
        put_u32(&mut bytes, 16 + 8 * index, *kind);
        put_u32(&mut bytes, 20 + 8 * index, u32_of(type_directories + 24 * index) | 0x8000_0000);
        directory(
            &mut bytes,
            type_directories + 24 * index,
            *id,
            u32_of(resource_directories + 24 * index) | 0x8000_0000,
        );
        directory(
            &mut bytes,
            resource_directories + 24 * index,
            LANGUAGE,
            u32_of(data_entries + 16 * index),
        );
        let entry = data_entries + 16 * index;
        put_u32(&mut bytes, entry, RESOURCES_ADDRESS + u32_of(data_offsets[index]));
        put_u32(&mut bytes, entry + 4, u32_of(data[index].len()));
        put_u32(&mut bytes, entry + 8, 1252);
        bytes[data_offsets[index]..data_offsets[index] + data[index].len()].copy_from_slice(&data[index]);
    }
    bytes
}

/// A PE32+ launcher with `.text`, `.rsrc` and `.reloc`, as the launcher archive has them. A patched `.rsrc` grows past
/// the section alignment, so the patch moves `.reloc` in the file and in memory.
fn template() -> Vec<u8> {
    let resources = template_resources();
    let resources_raw = resources.len().next_multiple_of(FILE_ALIGNMENT);
    let reloc_address = RESOURCES_ADDRESS + u32_of(resources.len()).next_multiple_of(SECTION_ALIGNMENT);
    let mut bytes = vec![0; FILE_ALIGNMENT];
    bytes[..2].copy_from_slice(b"MZ");
    put_u32(&mut bytes, 0x3C, 0x40);
    bytes[0x40..0x44].copy_from_slice(b"PE\0\0");
    put_u16(&mut bytes, 0x44, 0x8664);
    put_u16(&mut bytes, 0x46, 3);
    put_u16(&mut bytes, 0x54, 240);
    put_u16(&mut bytes, 0x56, 0x22);
    let optional = 0x58;
    put_u16(&mut bytes, optional, 0x20B);
    put_u32(&mut bytes, optional + 32, SECTION_ALIGNMENT);
    put_u32(&mut bytes, optional + 36, u32_of(FILE_ALIGNMENT));
    put_u32(&mut bytes, optional + 56, reloc_address + SECTION_ALIGNMENT);
    put_u32(&mut bytes, optional + 60, u32_of(FILE_ALIGNMENT));
    put_u16(&mut bytes, optional + 68, 3);
    put_u32(&mut bytes, optional + 108, 16);
    put_u32(&mut bytes, optional + 112 + 16, RESOURCES_ADDRESS);
    put_u32(&mut bytes, optional + 112 + 20, u32_of(resources.len()));
    put_u32(&mut bytes, optional + 112 + 40, reloc_address);
    put_u32(&mut bytes, optional + 112 + 44, 0xC);
    let sections = [
        (".text", 0x10, 0x1000, FILE_ALIGNMENT, 0x6000_0020),
        (".rsrc", u32_of(resources.len()), RESOURCES_ADDRESS, resources_raw, 0x4000_0040),
        (".reloc", 0xC, reloc_address, FILE_ALIGNMENT, 0x4200_0040),
    ];
    let mut pointer = FILE_ALIGNMENT;
    for (index, (name, virtual_size, address, raw, characteristics)) in sections.iter().enumerate() {
        let header = optional + 240 + 40 * index;
        bytes[header..header + name.len()].copy_from_slice(name.as_bytes());
        put_u32(&mut bytes, header + 8, *virtual_size);
        put_u32(&mut bytes, header + 12, *address);
        put_u32(&mut bytes, header + 16, u32_of(*raw));
        put_u32(&mut bytes, header + 20, u32_of(pointer));
        put_u32(&mut bytes, header + 36, *characteristics);
        pointer += raw;
    }
    bytes.extend(pattern(2, FILE_ALIGNMENT));
    let mut resources = resources;
    resources.resize(resources_raw, 0);
    bytes.extend(resources);
    bytes.extend(pattern(3, 0xC));
    bytes.resize(bytes.len().next_multiple_of(FILE_ALIGNMENT), 0);
    bytes
}

/// An `.ico` file with two images, so the patch replaces the image of the template and adds one.
fn icon_file() -> Vec<u8> {
    let images = [(16u8, pattern(4, 0xB03)), (32, pattern(5, 0x2F1))];
    let mut bytes = vec![0, 0, 1, 0, 2, 0];
    let mut offset = 6 + 16 * images.len();
    for (size, image) in &images {
        bytes.extend_from_slice(&[*size, *size, 0, 0, 1, 0, 32, 0]);
        bytes.extend_from_slice(&u32_of(image.len()).to_le_bytes());
        bytes.extend_from_slice(&u32_of(offset).to_le_bytes());
        offset += image.len();
    }
    for (_, image) in images {
        bytes.extend(image);
    }
    bytes
}

/// The `KEY=VALUE` lines of a properties file of the generator, in their order.
fn properties(name: &str) -> Vec<(String, String)> {
    read_text(testdata(&format!("windows-launcher/{name}")))
        .lines()
        .map(|line| {
            let (key, value) = line.split_once('=').unwrap();
            (key.to_owned(), value.to_owned())
        })
        .collect()
}

#[test]
fn the_inputs_of_the_goldens_are_the_test_template_and_icon() {
    for (name, bytes) in [("template.exe", template()), ("product.ico", icon_file())] {
        let golden = testdata(&format!("windows-launcher/{name}"));
        if std::env::var_os(UPDATE_GOLDENS_ENV).is_some() {
            std::fs::write(&golden, &bytes).unwrap();
        }
        assert!(
            read_bytes(&golden) == bytes,
            "{name}; set {UPDATE_GOLDENS_ENV} to rewrite it, then run the generator"
        );
    }
}

/// The patched launchers equal the launchers that the launcher generator writes for the same inputs, byte for byte.
#[test]
fn the_patch_writes_the_bytes_of_the_launcher_generator() {
    let template = read_bytes(testdata("windows-launcher/template.exe"));
    let icon = read_bytes(testdata("windows-launcher/product.ico"));
    for (properties_file, file_name, icon) in [
        ("gui.properties", "acme64.exe", Some((icon.as_slice(), ICON_ID))),
        ("console.properties", "acme.exe", None),
    ] {
        let mut strings: Vec<(&str, String)> = Vec::new();
        let properties = properties(properties_file);
        for (key, value) in &properties {
            strings.push((key, value.clone()));
        }
        strings.push(("OriginalFilename", file_name.to_owned()));
        let patched = patch_launcher(&template, &strings, icon).unwrap();
        let expected = read_bytes(testdata(&format!("windows-launcher/{file_name}")));
        let first_difference = patched.iter().zip(&expected).position(|(left, right)| left != right);
        assert!(
            patched == expected,
            "{file_name}: {} bytes, the generator wrote {}, first difference at {first_difference:?}",
            patched.len(),
            expected.len()
        );
    }
}

#[test]
fn the_icon_identifier_is_the_last_definition_of_the_header() {
    let header = read_text(testdata("windows-launcher/resource.h"));
    assert_eq!(icon_id(&header).unwrap(), ICON_ID);
    assert_eq!(icon_id("#define IDI_WINLAUNCHER 1\n#define IDI_WINLAUNCHER\t\t7\n").unwrap(), 7);
    for header in [
        "",
        "#define IDI_WINLAUNCHER",
        "#define IDI_WINLAUNCHER 7 // icon",
        "#define  IDI_WINLAUNCHER 7",
        "#define IDI_WINLAUNCHER7",
    ] {
        require_error(icon_id(header), "the resource header defines no IDI_WINLAUNCHER");
    }
}

#[test]
fn the_product_version_pads_the_build_number() {
    assert_eq!(product_version("271.4375", "JB").unwrap(), "271.4375.0.0-JB");
    assert_eq!(product_version("271.SNAPSHOT", "IU").unwrap(), "271.0.0.0-IU");
    assert_eq!(product_version("271-SNAPSHOT", "IU").unwrap(), "271.0.0.0-IU");
    assert_eq!(product_version("271.4375.12.3", "IU").unwrap(), "271.4375.12.3-IU");
    require_error(
        product_version("271.1.2.3.4", "IU"),
        "the build number 271.1.2.3.4 has more than four parts",
    );
    assert_eq!(version_number("271.4375.0.0-JB").unwrap(), [271, 4375, 0, 0]);
    require_error(version_number("271.4375.0-JB"), "the version 271.4375.0 has 3 parts, not four");
    require_error(
        version_number("271.70000.0.0-JB"),
        "the version 271.70000.0.0 has the part 70000, which is larger than 65535",
    );
    require_error(
        version_number("271.x.0.0"),
        "the version 271.x.0.0 has the part \"x\", which is not a number",
    );
}

fn application_info(name: &str) -> ApplicationInfo {
    let replacements: Vec<Replacement> = Vec::new();
    ApplicationInfo::load(&testdata(&format!("application-info/{name}")), &replacements, None, 1_767_225_600).unwrap()
}

#[test]
fn the_strings_follow_the_application_info() {
    let info = application_info("idea.xml");
    let product = LauncherProduct {
        application_info: &info,
        product_code: "IU",
        build_number: "263.SNAPSHOT",
        build_date_seconds: 1_767_225_600,
    };
    let name = info.product_name_with_edition();
    let company = &info.company_name;
    assert_eq!(
        launcher_strings(&product, LauncherKind::Gui, "idea64.exe").unwrap(),
        vec![
            ("CompanyName", company.clone()),
            ("LegalCopyright", format!("Copyright 2000-2026 {company}")),
            ("ProductName", name.clone()),
            ("ProductVersion", "263.0.0.0-IU".to_owned()),
            ("FileDescription", format!("{name} (GUI launcher)")),
            ("OriginalFilename", "idea64.exe".to_owned()),
        ]
    );
    let console = launcher_strings(&product, LauncherKind::Console, "idea.exe").unwrap();
    assert_eq!(console[4], ("FileDescription", format!("{name} (console launcher)")));

    // The `ide_build_date_in_seconds` flag of an installer build: 2027-03-04T05:06:07Z.
    let installer = LauncherProduct {
        build_date_seconds: 1_804_136_767,
        ..product
    };
    let strings = launcher_strings(&installer, LauncherKind::Gui, "idea64.exe").unwrap();
    assert_eq!(strings[1], ("LegalCopyright", format!("Copyright 2000-2027 {company}")));

    let mut accented = info.clone();
    accented.full_product_name = "Idée".to_owned();
    let product = LauncherProduct {
        application_info: &accented,
        ..product
    };
    require_error(
        launcher_strings(&product, LauncherKind::Gui, "idea64.exe"),
        "the ProductName of the launcher is \"Idée\"; the tool supports printable ASCII without a backslash and without a leading blank",
    );
}

#[test]
fn the_patch_refuses_what_the_generator_would_break() {
    let template = template();
    let strings = [("ProductVersion", "1.0.0.0-IU".to_owned())];
    let patch = |bytes: &[u8]| patch_launcher(bytes, &strings, None);

    let mut signed = template.clone();
    put_u32(&mut signed, 0x58 + 112 + 32, 0x5000);
    require_error(
        patch(&signed),
        "the launcher has a certificate, which the generator would keep in the directory and drop from the file",
    );

    let mut overlay = template.clone();
    overlay.extend_from_slice(&[1, 2, 3]);
    require_error(
        patch(&overlay),
        "the launcher has 3 bytes after its last section, which the generator drops",
    );

    let mut named = template.clone();
    // `NumberOfNamedEntries` of the root directory, at the start of `.rsrc`.
    put_u16(&mut named, 2 * FILE_ALIGNMENT + 12, 1);
    require_error(
        patch(&named),
        "the resource directory at 0x0 has 1 name entries, and the tool supports identifier entries only",
    );

    let mut not_pe = template.clone();
    not_pe[0x40] = b'X';
    require_error(patch(&not_pe), "the launcher has no PE signature at 0x40");

    require_error(
        patch_launcher(&template, &[("Comments", "x".to_owned())], None),
        "the string table of the version info has no string Comments",
    );

    let no_image = [0, 0, 1, 0, 0, 0];
    require_error(
        patch_launcher(&template, &strings, Some((&no_image, ICON_ID))),
        "the launcher has 1 icon images, more than the 0 images of the icon file",
    );
    require_error(
        patch_launcher(&template, &strings, Some((&icon_file(), 7))),
        "the launcher has no resource 7 of the type 14",
    );
}

/// The tool writes the launchers that the options name, on a Windows platform only. The icon is the Windows icon of the
/// home in the variant of the EAP flag, and only a language server goes without it.
#[test]
fn the_tool_writes_the_windows_launchers() {
    let dir = tempfile::tempdir().unwrap();
    let path = |name: &str| dir.path().join(name).display().to_string();
    std::fs::write(path("empty"), "").unwrap();
    // A model without the batch scripts, so the home files are the icon alone.
    let mut model: serde_json::Value = serde_json::from_str(&read_text(testdata("model.json"))).unwrap();
    model["windowsBatchLaunchers"] = serde_json::Value::Bool(false);
    std::fs::write(path("model.json"), model.to_string()).unwrap();
    model["languageServer"] = serde_json::Value::Bool(true);
    std::fs::write(path("server-model.json"), model.to_string()).unwrap();
    let launcher_dir = testdata("windows-launcher");
    let base = |platform: &str, model: &str| {
        vec![
            format!("--model={}", path(model)),
            format!("--platform={platform}"),
            format!("--application-info={}", testdata("application-info/idea.xml").display()),
            format!("--build-number={}", testdata("build.txt").display()),
            "--build-date-seconds=1767225600".to_owned(),
            format!("--opened-packages={}", path("empty")),
            format!("--idea-properties={}", path("empty")),
            format!("--common-vmoptions={}", path("empty")),
            format!("--build-txt-out={}", path("build.txt")),
            format!("--idea-properties-out={}", path("idea.properties")),
            format!("--vmoptions-out={}", path("vmoptions")),
            format!("--product-info-out={}", path("product-info.json")),
            format!("--core-classpath-jar-names={}", testdata("core-classpath.txt").display()),
        ]
    };
    let header = format!("--windows-resource-header={}", launcher_dir.join("resource.h").display());
    let launchers = [
        format!("--windows-gui-launcher={}", launcher_dir.join("template.exe").display()),
        format!("--windows-gui-launcher-out={}", path("bin/idea64.exe")),
        format!("--windows-console-launcher={}", launcher_dir.join("template.exe").display()),
        format!("--windows-console-launcher-out={}", path("bin/idea.exe")),
        header.clone(),
    ];
    let icon = launcher_dir.join("product.ico").display().to_string();
    let home_icon = [
        format!("--home-files-out={}", path("home")),
        "--home-file=bin/idea.ico".to_owned(),
        format!("--home-icon=bin/idea.ico={}", path("empty")),
        format!("--home-eap-icon=bin/idea.ico={icon}"),
    ];
    let mut args = base("windows_x64", "model.json");
    args.extend(launchers.iter().cloned());
    args.extend(home_icon.iter().cloned());
    let result = testkit::run_tool(run, &args);
    assert_eq!((result.code, result.errors.as_str()), (0, ""));
    let template_without_icon = patch_launcher(
        &read_bytes(launcher_dir.join("template.exe")),
        &launcher_strings(
            &LauncherProduct {
                application_info: &application_info("idea.xml"),
                product_code: "IU",
                build_number: "263.SNAPSHOT",
                build_date_seconds: 1_767_225_600,
            },
            LauncherKind::Gui,
            "idea64.exe",
        )
        .unwrap(),
        None,
    )
    .unwrap();
    for name in ["bin/idea64.exe", "bin/idea.exe"] {
        let launcher = read_bytes(path(name));
        let file_name: Vec<u8> = name.trim_start_matches("bin/").encode_utf16().flat_map(u16::to_le_bytes).collect();
        assert!(
            launcher.windows(file_name.len()).any(|window| window == file_name),
            "{name} names itself as OriginalFilename"
        );
        // The fixture is an EAP product, so the launcher holds the images of the EAP icon.
        assert!(launcher.len() > template_without_icon.len(), "{name} holds the EAP icon");
    }

    let mut without_icon = base("windows_x64", "model.json");
    without_icon.extend(launchers.iter().cloned());
    let result = testkit::run_tool(run, &without_icon);
    assert_eq!(
        result.errors,
        format!(
            "ERROR: {}: the Windows launchers need the home icon bin/idea.ico, which the home icons do not name\n",
            path("model.json")
        )
    );

    let mut server = base("windows_x64", "server-model.json");
    server.extend(launchers.iter().cloned());
    let result = testkit::run_tool(run, &server);
    assert_eq!(
        (result.code, result.errors.as_str()),
        (0, ""),
        "a language server keeps the icon of the template"
    );

    let mut on_linux = base("linux_x64", "model.json");
    on_linux.extend(launchers.iter().cloned());
    let result = testkit::run_tool(run, &on_linux);
    assert_eq!(
        result.errors,
        "ERROR: a Windows launcher is requested, but linux_x64 is not a Windows platform\n"
    );

    let mut header_only = base("windows_x64", "model.json");
    header_only.push(header);
    let result = testkit::run_tool(run, &header_only);
    assert_eq!(
        (result.code, result.errors.as_str()),
        (2, "ERROR: --windows-resource-header goes with a Windows launcher\n")
    );

    let mut template_only = base("windows_x64", "model.json");
    template_only.push(launchers[0].clone());
    let result = testkit::run_tool(run, &template_only);
    assert_eq!(
        (result.code, result.errors.as_str()),
        (2, "ERROR: --windows-gui-launcher and --windows-gui-launcher-out go together\n")
    );
}

/// The launchers of the embedded frontend take the application info of the frontend with the overrides of the product,
/// the product code of the frontend and the icon of the variant of its EAP flag.
#[test]
fn the_tool_writes_the_launchers_of_the_embedded_frontend() {
    let dir = tempfile::tempdir().unwrap();
    let path = |name: &str| dir.path().join(name).display().to_string();
    std::fs::write(path("empty"), "").unwrap();
    let launcher_dir = testdata("windows-launcher");
    let mut args = vec![
        format!("--model={}", testdata("model.json").display()),
        "--platform=windows_x64".to_owned(),
        format!("--application-info={}", testdata("application-info/idea.xml").display()),
        format!("--build-number={}", testdata("build.txt").display()),
        "--build-date-seconds=1767225600".to_owned(),
        format!("--opened-packages={}", path("empty")),
        format!("--idea-properties={}", path("empty")),
        format!("--common-vmoptions={}", path("empty")),
        format!("--build-txt-out={}", path("build.txt")),
        format!("--idea-properties-out={}", path("idea.properties")),
        format!("--vmoptions-out={}", path("vmoptions")),
        format!("--product-info-out={}", path("product-info.json")),
        format!("--core-classpath-jar-names={}", testdata("core-classpath.txt").display()),
        format!("--windows-resource-header={}", launcher_dir.join("resource.h").display()),
    ];
    let frontend = [
        format!("--frontend-windows-gui-launcher={}", launcher_dir.join("template.exe").display()),
        format!("--frontend-windows-gui-launcher-out={}", path("bin/jetbrains_client64.exe")),
        format!("--frontend-application-info={}", testdata("application-info/client.xml").display()),
        "--frontend-product-code=JBC".to_owned(),
        format!("--frontend-windows-icon={}", path("empty")),
        format!("--frontend-windows-eap-icon={}", launcher_dir.join("product.ico").display()),
    ];
    let mut complete = args.clone();
    complete.extend(frontend.iter().cloned());
    let result = testkit::run_tool(run, &complete);
    assert_eq!((result.code, result.errors.as_str()), (0, ""));

    let host = application_info("idea.xml");
    let client = ApplicationInfo::load(
        &testdata("application-info/client.xml"),
        &[],
        Some(&testdata("application-info/idea.xml")),
        1_767_225_600,
    )
    .unwrap();
    assert_eq!(
        client.product_name_with_edition(),
        host.full_product_name,
        "the host names the frontend"
    );
    let product = LauncherProduct {
        application_info: &client,
        product_code: "JBC",
        build_number: "263.SNAPSHOT",
        build_date_seconds: 1_767_225_600,
    };
    let strings = launcher_strings(&product, LauncherKind::Gui, "jetbrains_client64.exe").unwrap();
    assert_eq!(strings[3], ("ProductVersion", "263.0.0.0-JBC".to_owned()));
    let expected = patch_launcher(
        &read_bytes(launcher_dir.join("template.exe")),
        &strings,
        Some((&read_bytes(launcher_dir.join("product.ico")), ICON_ID)),
    )
    .unwrap();
    assert!(
        read_bytes(path("bin/jetbrains_client64.exe")) == expected,
        "the EAP icon and the strings of the frontend"
    );

    args.push(frontend[0].clone());
    args.push(frontend[1].clone());
    let result = testkit::run_tool(run, &args);
    assert_eq!(
        (result.code, result.errors.as_str()),
        (
            2,
            "ERROR: a frontend Windows launcher, --frontend-application-info, --frontend-product-code, --frontend-windows-icon and \
             --frontend-windows-eap-icon go together\n"
        )
    );
}
