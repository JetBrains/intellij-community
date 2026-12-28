//! The stream over the published socket of an Apple `container` worker.

use std::io;
use std::path::Path;
use std::pin::Pin;
use std::task::{Context, Poll};

use avl_host_sys::GuestStream;
use tokio::io::{AsyncRead, AsyncWrite, ReadBuf};

/// A connection to the published socket `path`. A socket that does not answer is a refused stream, as a relay that
/// exits is on the other backends.
pub(super) async fn connect_socket(path: &Path, worker: &str) -> GuestStream {
    match tokio::net::UnixStream::connect(path).await {
        Ok(stream) => GuestStream::from_io(Published {
            stream,
            refusal: format!("nothing listens behind {} in {worker}", path.display()),
            delivered: false,
        }),
        Err(error) => GuestStream::refused(format!("cannot connect to {} of {worker}: {error}", path.display())),
    }
}

/// A stream over the published socket.
///
/// The engine accepts a connection before it connects to the guest, so a daemon that does not listen is an end of the
/// stream before the first byte. That end reads as [`io::ErrorKind::ConnectionRefused`], as the HTTP client expects it.
struct Published<S> {
    stream: S,
    refusal: String,
    delivered: bool,
}

impl<S> Published<S> {
    /// `error`, or the refusal when the stream delivered no byte yet.
    fn failure(&self, error: io::Error) -> io::Error {
        if self.delivered {
            return error;
        }
        io::Error::new(io::ErrorKind::ConnectionRefused, format!("{}: {error}", self.refusal))
    }

    fn checked<T>(&self, polled: Poll<io::Result<T>>) -> Poll<io::Result<T>> {
        polled.map_err(|error| self.failure(error))
    }
}

impl<S: AsyncRead + Unpin> AsyncRead for Published<S> {
    fn poll_read(mut self: Pin<&mut Self>, cx: &mut Context<'_>, buf: &mut ReadBuf<'_>) -> Poll<io::Result<()>> {
        let before = buf.filled().len();
        let polled = Pin::new(&mut self.stream).poll_read(cx, buf);
        if matches!(polled, Poll::Ready(Ok(()))) && buf.capacity() > before {
            if buf.filled().len() > before {
                self.delivered = true;
            } else if !self.delivered {
                return Poll::Ready(Err(self.failure(io::ErrorKind::UnexpectedEof.into())));
            }
        }
        self.checked(polled)
    }
}

impl<S: AsyncWrite + Unpin> AsyncWrite for Published<S> {
    fn poll_write(mut self: Pin<&mut Self>, cx: &mut Context<'_>, buf: &[u8]) -> Poll<io::Result<usize>> {
        let polled = Pin::new(&mut self.stream).poll_write(cx, buf);
        self.checked(polled)
    }

    fn poll_flush(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        let polled = Pin::new(&mut self.stream).poll_flush(cx);
        self.checked(polled)
    }

    fn poll_shutdown(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        let polled = Pin::new(&mut self.stream).poll_shutdown(cx);
        self.checked(polled)
    }
}
