// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs::{self, File};
use std::io::Read as _;

use testkit::TempDir;

use crate::blockmap::{Chunk, base64, block_map_json, chunks, hash_json, write_block_map};

/// The bytes of the xorshift32 generator with the seed 1, the low byte of each state.
fn xorshift(count: usize) -> Vec<u8> {
    let mut state: u32 = 1;
    (0..count)
        .map(|_| {
            state ^= state << 13;
            state ^= state >> 17;
            state ^= state << 5;
            state.to_le_bytes()[0]
        })
        .collect()
}

fn expected(chunks: &[(&str, usize)]) -> Vec<Chunk> {
    let mut offset = 0;
    chunks
        .iter()
        .map(|(hash, length)| {
            let chunk = Chunk {
                hash: (*hash).to_owned(),
                offset,
                length: *length,
            };
            offset += length;
            chunk
        })
        .collect()
}

/// The expected values are the output of `BlockMap` and `FileHash` of `com.jetbrains.plugin.blockmap.core` 1.0.10 for
/// the same bytes, written by jackson-jr as the Kotlin build writes them.
#[test]
fn the_chunks_and_the_text_are_those_of_the_kotlin_library() {
    assert_eq!(
        block_map_json(&chunks(&[][..]).unwrap()),
        r#"{"algorithm":"SHA-256","chunks":[],"maxSize":16384,"minSize":512,"normalSize":2048}"#
    );
    assert_eq!(
        hash_json("47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU="),
        r#"{"algorithm":"SHA-256","hash":"47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU="}"#
    );
    assert_eq!(
        block_map_json(&chunks(&xorshift(100)[..]).unwrap()),
        r#"{"algorithm":"SHA-256","chunks":[{"hash":"wGR2TXWQFuphfZI6UnI4PypSE0Q4lbtbWq6C+JqVako=","length":100,"offset":0}],"maxSize":16384,"minSize":512,"normalSize":2048}"#
    );
    assert_eq!(
        chunks(&xorshift(40000)[..]).unwrap(),
        expected(&[
            ("M61C7WtlbMLLbcYyn9bHcHJZVSaF/1+IUdDRsEDR2Vo=", 2377),
            ("cYi4E3CknIiRsvKXFusoT4s3u0nbOASaOEUYubaMyJk=", 2484),
            ("JP15rsmVI0hbHvdQcJX6DXMqVUC/cgDS6F5uRIUWBOc=", 2240),
            ("rC9pmi3vpQT6DdADgNB9SfS7s5blZ5RW0wBaY46gqaA=", 3455),
            ("goN9iAMOyAQh6+MerZoupJ1OKdDHJylUMCkhLAr17RU=", 635),
            ("tYkwXvjVRyKsM4lP/5LliATC4OHm5cUZOCnryqpBzrI=", 5575),
            ("ZERXxg2GiG5suj8CDz9KQu1L95+QQf55HdJXn/ZndGs=", 2619),
            ("tXkCCtcosyhEvFKDM1fb2k80KfZ0tVWr0lg89Mtuspc=", 576),
            ("aNjuqIh4BpyGgi8Xi3wSr3wkWyboqdT6GnXPDT8E7Bw=", 2478),
            ("Skje2IMUjAcwIlRe+2img8gqrrr2aYaGfOdTfGURwHI=", 3067),
            ("ldx0gTdyZSooCTyE9awJoh0ngLfWGZ6U5eRJrS9cVjU=", 1379),
            ("jnzBvMDhktAQaVD1y9s4XiNgxW9mSCfqi8MFnqzqQgE=", 1162),
            ("zCf6DxWJVswKsIdMQQ0Bk6ye8nOMPU3nbWE/J6O021Q=", 618),
            ("H1lI+62MhbtzmU1uYpu4HTGBrk90DCdc9VLstb3arFs=", 3224),
            ("6h0QW2dh3sFhmlXnI3ZD7STZUPt6Len+s06VryCzTwQ=", 3155),
            ("/8C7AKz20uXwFWXSJw78eEwyZm3LeY2BcdlgH4y0OSQ=", 2941),
            ("yaX9Wfe2zXX3Ee5UfI7lX5acvhI33rAAZZkpYUn2XAc=", 2015),
        ])
    );
    // Zeros never match a mask, so each chunk but the last has the maximum size.
    assert_eq!(
        chunks(&vec![0u8; 40000][..]).unwrap(),
        expected(&[
            ("T+e1mvbeO2ZbZ3iMwvmYkquCfvrjpGc0Kzu047yOW/4=", 16384),
            ("T+e1mvbeO2ZbZ3iMwvmYkquCfvrjpGc0Kzu047yOW/4=", 16384),
            ("cxVxMcVjNQTHVViTBfqjRgdT9t9QEbCPDMQPXM8LJ24=", 7232),
        ])
    );
}

#[test]
fn the_block_map_and_the_hash_go_beside_the_zip() {
    let temporary = TempDir::new();
    let zip = temporary.path().join("plugin-1.0.zip");
    fs::write(&zip, xorshift(40000)).unwrap();
    write_block_map(&zip).unwrap();
    assert_eq!(
        fs::read_to_string(temporary.path().join("plugin-1.0.zip.hash.json")).unwrap(),
        r#"{"algorithm":"SHA-256","hash":"QURfBmRnN2eJUQPeb6jneyUjfpTT6IWW/2Xn81n2148="}"#
    );
    let mut archive = zip::ZipArchive::new(File::open(temporary.path().join("plugin-1.0.zip.blockmap.zip")).unwrap()).unwrap();
    assert_eq!(archive.len(), 1);
    let mut text = String::new();
    archive.by_name("blockmap.json").unwrap().read_to_string(&mut text).unwrap();
    assert_eq!(text, block_map_json(&chunks(&xorshift(40000)[..]).unwrap()));
}

#[test]
fn base64_pads_as_the_java_encoder() {
    assert_eq!(base64(b""), "");
    assert_eq!(base64(b"f"), "Zg==");
    assert_eq!(base64(b"fo"), "Zm8=");
    assert_eq!(base64(b"foo"), "Zm9v");
    assert_eq!(base64(&[0xfb, 0xff]), "+/8=");
}
