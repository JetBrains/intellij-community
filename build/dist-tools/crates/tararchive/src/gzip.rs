// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! A gzip stream of one member whose blocks compress on several threads.
//!
//! The writer cuts its input into blocks of [`BLOCK_SIZE`] bytes and compresses each block on its own, with no window of
//! the block before it. Each block before the last ends with a sync flush, so the next block starts at a byte boundary and
//! all blocks make one deflate stream, as `pigz --independent` writes it. The last block ends the stream. Only the block
//! size and the level decide the bytes, so the thread count does not change them. A reader of gzip sees one member.

use std::cell::RefCell;
use std::collections::VecDeque;
use std::io::{self, Write};
use std::sync::mpsc::{self, Receiver};

use flate2::{Compress, Compression, Crc, FlushCompress, Status};

thread_local! {
    static WORKER_COMPRESS: RefCell<Compress> = RefCell::new(Compress::new(Compression::default(), false));
}

/// The size of the input of one block. A block has its own window, so a larger block compresses a little better.
pub(crate) const BLOCK_SIZE: usize = 1 << 20;

/// The gzip header of `flate2::write::GzEncoder` at the default level: no file name, no time, and an unknown OS.
const HEADER: [u8; 10] = [0x1f, 0x8b, 8, 0, 0, 0, 0, 0, 0, 255];

/// One compressed block and the CRC of its input.
struct Deflated {
    data: Vec<u8>,
    crc: Crc,
}

/// Writes a gzip stream into `inner`. The pool compresses the blocks, and the writer writes them in input order.
pub(crate) struct ParallelGzWriter<W: Write> {
    inner: W,
    pool: rayon::ThreadPool,
    /// The most blocks that wait for the pool or for their turn. Each one holds its input and its output in memory.
    max_pending: usize,
    block: Vec<u8>,
    pending: VecDeque<Receiver<io::Result<Deflated>>>,
    crc: Crc,
}

impl<W: Write> ParallelGzWriter<W> {
    /// Writes the gzip header into `inner` and starts a pool of `threads` threads.
    pub(crate) fn new(mut inner: W, threads: usize) -> io::Result<Self> {
        let pool = rayon::ThreadPoolBuilder::new()
            .num_threads(threads)
            .build()
            .map_err(io::Error::other)?;
        inner.write_all(&HEADER)?;
        Ok(Self {
            inner,
            pool,
            max_pending: 2 * threads,
            block: Vec::with_capacity(BLOCK_SIZE),
            pending: VecDeque::new(),
            crc: Crc::new(),
        })
    }

    /// Compresses the rest of the input as the last block, writes the trailer, and returns `inner`.
    pub(crate) fn finish(mut self) -> io::Result<W> {
        self.submit(true)?;
        while !self.pending.is_empty() {
            self.write_next()?;
        }
        self.inner.write_all(&self.crc.sum().to_le_bytes())?;
        self.inner.write_all(&self.crc.amount().to_le_bytes())?;
        Ok(self.inner)
    }

    fn submit(&mut self, last: bool) -> io::Result<()> {
        let block = std::mem::replace(&mut self.block, Vec::with_capacity(if last { 0 } else { BLOCK_SIZE }));
        let (sender, receiver) = mpsc::sync_channel(1);
        self.pool.spawn(move || {
            // The writer drops the receiver only when it stops with an error, and then no one reads the block.
            let _ = sender.send(deflate(&block, last));
        });
        self.pending.push_back(receiver);
        while self.pending.len() > self.max_pending {
            self.write_next()?;
        }
        Ok(())
    }

    fn write_next(&mut self) -> io::Result<()> {
        let Some(receiver) = self.pending.pop_front() else {
            return Ok(());
        };
        let deflated = receiver
            .recv()
            .map_err(|error| io::Error::other(format!("a compression thread stopped: {error}")))??;
        self.crc.combine(&deflated.crc);
        self.inner.write_all(&deflated.data)
    }
}

impl<W: Write> Write for ParallelGzWriter<W> {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        let count = buf.len().min(BLOCK_SIZE - self.block.len());
        self.block.extend_from_slice(&buf[..count]);
        if self.block.len() == BLOCK_SIZE {
            self.submit(false)?;
        }
        Ok(count)
    }

    /// Does nothing: a block goes to the pool only when it is full, so that the input alone decides the blocks.
    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

/// The deflate data of one block: a sync flush at its end, or the end of the stream for the last block.
fn deflate(input: &[u8], last: bool) -> io::Result<Deflated> {
    WORKER_COMPRESS.with(|cell| {
        let mut compress = cell.borrow_mut();
        compress.reset();
        deflate_with(&mut compress, input, last)
    })
}

fn deflate_with(compress: &mut Compress, input: &[u8], last: bool) -> io::Result<Deflated> {
    let flush = if last { FlushCompress::Finish } else { FlushCompress::Sync };
    // Above the worst case of deflate, so one call compresses the whole block.
    let mut data = Vec::with_capacity(input.len() + input.len() / 64 + 1024);
    loop {
        let read = usize::try_from(compress.total_in()).map_err(io::Error::other)?;
        if data.len() == data.capacity() {
            data.reserve(BLOCK_SIZE / 16);
        }
        let status = compress.compress_vec(&input[read..], &mut data, flush).map_err(io::Error::other)?;
        let consumed = usize::try_from(compress.total_in()).map_err(io::Error::other)? == input.len();
        let done = match status {
            Status::StreamEnd => true,
            Status::Ok | Status::BufError => !last && consumed && data.len() < data.capacity(),
        };
        if done {
            break;
        }
    }
    let mut crc = Crc::new();
    crc.update(input);
    Ok(Deflated { data, crc })
}

#[cfg(test)]
mod tests;
