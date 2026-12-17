// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::io::{Read, Write};

use flate2::Compression;
use flate2::read::{GzDecoder, MultiGzDecoder};
use flate2::write::GzEncoder;

use super::{BLOCK_SIZE, ParallelGzWriter};

/// Input that compresses as text does: words of a small vocabulary in an order that a linear congruential generator gives.
fn input(size: usize) -> Vec<u8> {
    const WORDS: [&[u8]; 8] = [
        b"plugin ",
        b"module ",
        b"jar ",
        b"descriptor\n",
        b"0x3f ",
        b"layout ",
        b"home/",
        b"\x00\x01",
    ];
    let mut state: u64 = 17;
    let mut result = Vec::with_capacity(size + 16);
    while result.len() < size {
        state = state
            .wrapping_mul(6_364_136_223_846_793_005)
            .wrapping_add(1_442_695_040_888_963_407);
        result.extend_from_slice(WORDS[usize::try_from(state >> 61).unwrap()]);
        result.push(u8::try_from(state >> 56).unwrap());
    }
    result.truncate(size);
    result
}

fn compress(data: &[u8], threads: usize, chunk: usize) -> Vec<u8> {
    let mut writer = ParallelGzWriter::new(Vec::new(), threads).unwrap();
    for part in data.chunks(chunk.max(1)) {
        writer.write_all(part).unwrap();
    }
    writer.finish().unwrap()
}

fn decompress_first_member(gzip: &[u8]) -> Vec<u8> {
    let mut result = Vec::new();
    GzDecoder::new(gzip).read_to_end(&mut result).unwrap();
    result
}

#[test]
fn the_stream_is_one_gzip_member_with_the_input() {
    for size in [0, 1, BLOCK_SIZE - 1, BLOCK_SIZE, BLOCK_SIZE + 1, 3 * BLOCK_SIZE + 17] {
        let data = input(size);
        let gzip = compress(&data, 4, 64 * 1024);
        // The decoder of one member reads the whole input, so the stream has no second member.
        assert_eq!(decompress_first_member(&gzip), data, "{size} bytes");
        let mut all_members = Vec::new();
        MultiGzDecoder::new(gzip.as_slice()).read_to_end(&mut all_members).unwrap();
        assert_eq!(all_members, data, "{size} bytes");
    }
}

#[test]
fn the_bytes_do_not_depend_on_the_thread_count_or_the_write_sizes() {
    let data = input(5 * BLOCK_SIZE / 2);
    let expected = compress(&data, 1, data.len());
    for (threads, chunk) in [(1, 512), (3, 8192), (8, BLOCK_SIZE + 3), (8, 1)] {
        assert!(
            compress(&data, threads, chunk) == expected,
            "{threads} threads, writes of {chunk} bytes"
        );
    }
}

#[test]
fn the_header_is_the_header_of_the_flate2_encoder() {
    let mut encoder = GzEncoder::new(Vec::new(), Compression::default());
    encoder.write_all(b"text").unwrap();
    let reference = encoder.finish().unwrap();
    assert_eq!(compress(b"text", 2, 4)[..10], reference[..10]);
}

#[test]
fn the_size_stays_near_the_size_of_one_stream() {
    let data = input(4 * BLOCK_SIZE);
    let mut encoder = GzEncoder::new(Vec::new(), Compression::default());
    encoder.write_all(&data).unwrap();
    let one_stream = encoder.finish().unwrap().len();
    let blocks = compress(&data, 4, data.len()).len();
    assert!(
        blocks * 100 <= one_stream * 101,
        "{blocks} bytes in blocks, {one_stream} bytes in one stream"
    );
}
