// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.bootstrap;

import com.intellij.execution.process.ProcessIOExecutorService;
import com.intellij.ide.BootstrapBundle;
import com.intellij.ide.CliResult;
import com.intellij.ide.SpecialConfigFiles;
import com.intellij.idea.AppExitCodes;
import com.intellij.idea.LoggerFactory;
import com.intellij.openapi.diagnostic.Attachment;
import com.intellij.openapi.diagnostic.DelegatingLogger;
import com.intellij.openapi.diagnostic.ExceptionWithAttachments;
import com.intellij.openapi.diagnostic.IdeaLogRecordFormatter;
import com.intellij.openapi.diagnostic.LogLevel;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.ui.User32Ex;
import com.intellij.util.Suppressions;
import com.intellij.util.system.OS;
import com.sun.tools.attach.VirtualMachine;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import java.io.BufferedReader;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StreamCorruptedException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.logging.LogRecord;

import static java.util.Objects.requireNonNullElse;

/**
 * The class ensures that only one IDE instance is running on the given pair of configuration/cache directories
 * and participates in the CLI bypassing arguments and relaying back exit codes and error messages.
 */
@ApiStatus.Internal
@SuppressWarnings("UseOptimizedEelFunctions")
public final class DirectoryLock {
  private static final CollectingLogger LOG = new CollectingLogger(DirectoryLock.class);

  public static final class DirectoryAccessException extends IOException {
    private DirectoryAccessException(Throwable t) {
      super(t);
    }
  }

  public static final class DirectoryConfigurationException extends RuntimeException { }

  public static final class CannotActivateException extends Exception implements ExceptionWithAttachments {
    private final @Nls String myMessage;
    private final Attachment[] myAttachments;

    private CannotActivateException(@Nls String message, String threadDump) {
      myMessage = message;
      myAttachments = new Attachment[]{
        new Attachment("debug.txt", LOG.messages()),
        new Attachment("threadDump.txt", threadDump),
      };
    }

    @Override
    public @Nls String getMessage() {
      return myMessage;
    }

    @Override
    @SuppressWarnings("SSBasedInspection")
    public @NotNull Attachment @NotNull [] getAttachments() {
      return myAttachments;
    }
  }

  private static final int UDS_PATH_LENGTH_LIMIT = 100;
  private static final int BUFFER_LENGTH = 16_384;
  private static final int MARKER = 0xFACADE;
  private static final int HEADER_LENGTH = 6;  // the marker (4 bytes) + a packet length (2 bytes)
  private static final String SERVER_THREAD_NAME = "External Command Listener";

  private static final AtomicInteger COUNT = new AtomicInteger();  // to ensure redirected port file uniqueness in tests
  private static final long CONNECT_TIMEOUT_MS = Integer.getInteger("ij.dir.lock.timeout", 5_000);
  private static final long WAIT_TIMEOUT_MS = Integer.getInteger("ij.dir.lock.wait", 1_000);
  private static final List<String> ACK_PACKET = List.of("<<ACK>>");

  /**
   * When {@code true}, the socket goes into the temp directory for a system path of any length, as for a long one.
   * An IDE in Docker on macOS needs it: a socket on a bind mount of Docker Desktop takes no permission change.
   */
  @VisibleForTesting
  public static final String REDIRECT_PROPERTY = "ij.dir.lock.redirect";

  private final long myPid = ProcessHandle.current().pid();
  private final Path myPortFile;
  private final Path myLockFile;
  private final boolean myFallbackMode;
  private final @Nullable Path myRedirectedPortFile;
  private final Function<List<String>, CliResult> myProcessor;

  private volatile @Nullable ServerSocketChannel myServerChannel = null;

  public DirectoryLock(@NotNull Path configPath, @NotNull Path systemPath, @NotNull Function<List<String>, CliResult> processor) {
    myPortFile = systemPath.resolve(SpecialConfigFiles.PORT_FILE);
    myLockFile = configPath.resolve(SpecialConfigFiles.LOCK_FILE);

    myFallbackMode = !areUdsSupported(myPortFile);

    LOG.debug("portFile=" + myPortFile + " lockFile=" + myLockFile + " fallback=" + myFallbackMode + " PID=" + myPid);

    if (!myFallbackMode && (myPortFile.toString().length() > UDS_PATH_LENGTH_LIMIT || Boolean.getBoolean(REDIRECT_PROPERTY))) {
      var baseDir = OS.CURRENT == OS.Windows ? Path.of(System.getenv("SystemRoot"), "Temp") : Path.of("/tmp");
      myRedirectedPortFile = baseDir.resolve(".ij_redirected_port_" + myPid + "_" + COUNT.incrementAndGet());
      LOG.debug("redirectedPortFile=" + myRedirectedPortFile);
    }
    else {
      myRedirectedPortFile = null;
    }

    myProcessor = processor;
  }

  private static boolean areUdsSupported(Path file) {
    var fs = file.getFileSystem();
    if (fs.getClass().getModule() != Object.class.getModule()) {
      if (!System.getProperty("java.vm.vendor", "").contains("JetBrains")) {
        return false;
      }
      try {
        fs.provider().getClass().getMethod("getSunPathForSocketFile", Path.class);
      }
      catch (NoSuchMethodException | SecurityException e) {
        return false;
      }
    }

    if (OS.CURRENT == OS.Windows) {
      try {
        SocketChannel.open(StandardProtocolFamily.UNIX).close();
      }
      catch (UnsupportedOperationException e) {
        return false;
      }
      catch (IOException ignored) { }
    }

    return true;
  }

  /**
   * Tries to grab a port file (thus locking the directories) and start listening for incoming requests.
   * Failing that, attempts to connect via the existing port file to an already running instance.
   * Returns {@code null} on successfully locking the directories, a non-null value on successfully activating another instance,
   * or throws a {@link CannotActivateException}.
   */
  public @Nullable CliResult lockOrActivate(@NotNull Path currentDirectory, @NotNull List<String> args) throws CannotActivateException, IOException {
    try {
      try {
        var configDir = NioFiles.createDirectories(myLockFile.getParent());
        var systemDir = NioFiles.createDirectories(myPortFile.getParent());
        if (Files.isSameFile(systemDir, configDir)) {
          throw new DirectoryConfigurationException();
        }
      }
      catch (IOException | SecurityException e) {
        throw new DirectoryAccessException(e);
      }

      var suppressed = new ArrayList<Exception>();
      var command = ProcessHandle.current().info().command().orElse("<unknown>");
      LOG.debug("current command: " + command);

      try {
        return tryListen();
      }
      catch (IOException e) {
        LOG.debug(e);
        suppressed.add(e);
      }

      try {
        return tryConnect(args, currentDirectory);
      }
      catch (IOException e) {
        LOG.debug(e);
        suppressed.add(e);
      }

      try {
        var otherPid = remotePID();
        LOG.debug("locked by the process " + otherPid);
        var otherProcess = ProcessHandle.of(otherPid).orElse(null);
        if (otherProcess != null) {
          var otherCommand = otherProcess.info().command().orElse(null);
          LOG.debug("still running, command: " + requireNonNullElse(otherCommand, "<unknown>"));
          if (otherCommand == null || command.equals(otherCommand)) {
            LOG.debug("waiting ...");
            try {
              otherProcess.onExit().get(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            }
            catch (Exception e) {
              suppressed.add(e);
              throw cannotActivate(command, otherPid, suppressed);
            }
            LOG.debug("... done waiting");
          }
        }
      }
      catch (IOException | NumberFormatException e) {
        LOG.debug(e);
        suppressed.add(e);
      }

      try {
        LOG.debug("deleting " + myLockFile);
        Files.deleteIfExists(myLockFile);
        LOG.debug("deleting " + myPortFile);
        Files.deleteIfExists(myPortFile);
        if (myRedirectedPortFile != null) {
          LOG.debug("deleting " + myRedirectedPortFile);
          Files.deleteIfExists(myRedirectedPortFile);
        }

        return tryListen();
      }
      catch (IOException e) {
        for (var exception : suppressed) e.addSuppressed(exception);
        throw e;
      }
    }
    finally {
      LOG.reset();
    }
  }

  private static CannotActivateException cannotActivate(String command, long pid, List<Exception> suppressed) {
    var threadDump = remoteThreadDump(pid);
    var cae = new CannotActivateException(BootstrapBundle.message("bootstrap.error.still.running", command, pid), threadDump);
    for (var exception : suppressed) cae.addSuppressed(exception);
    return cae;
  }

  @VisibleForTesting
  public void dispose() {
    dispose(true);
  }

  private void dispose(boolean deleteLockFile) {
    var serverChannel = myServerChannel;
    myServerChannel = null;
    if (serverChannel != null) {
      LOG.debug("cleaning up");
      Suppressions.runSuppressing(
        serverChannel::close,
        () -> {
          if (deleteLockFile) {
            Files.deleteIfExists(myLockFile);
          }
        },
        () -> Files.deleteIfExists(myPortFile),
        () -> {
          if (myRedirectedPortFile != null) {
            Files.deleteIfExists(myRedirectedPortFile);
          }
        }
      );
    }
  }

  private @Nullable CliResult tryListen() throws IOException {
    var serverChannel = ServerSocketChannel.open(myFallbackMode ? StandardProtocolFamily.INET : StandardProtocolFamily.UNIX);
    var address = getListenAddress();

    LOG.debug("binding to " + address);
    serverChannel.bind(address);
    myServerChannel = serverChannel;

    try {
      if (myFallbackMode) {
        var port = ((InetSocketAddress)serverChannel.getLocalAddress()).getPort();
        Files.writeString(myPortFile, String.valueOf(port), StandardOpenOption.TRUNCATE_EXISTING);
      }
      else {
        var portFile = myRedirectedPortFile != null ? myRedirectedPortFile : myPortFile;
        //noinspection DataFlowIssue
        if (Files.getFileAttributeView(portFile, PosixFileAttributeView.class) != null) {
          Files.setPosixFilePermissions(portFile, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        }
      }

      Files.writeString(myLockFile, Long.toString(myPid), StandardOpenOption.CREATE_NEW);
    }
    catch (IOException e) {
      LOG.debug(e);
      dispose(false);
      throw new IOException("Cannot lock the config directory " + myLockFile.getParent(), e);
    }

    new Thread(this::acceptConnections, SERVER_THREAD_NAME).start();
    return null;
  }

  private SocketAddress getListenAddress() throws IOException {
    if (myFallbackMode) {
      Files.writeString(myPortFile, "0", StandardOpenOption.CREATE_NEW);
      return new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), 0);
    }
    else if (myRedirectedPortFile != null) {
      Files.writeString(myPortFile, myRedirectedPortFile.toString(), StandardOpenOption.CREATE_NEW);
      return UnixDomainSocketAddress.of(myRedirectedPortFile);
    }
    else {
      return UnixDomainSocketAddress.of(myPortFile);
    }
  }

  private CliResult tryConnect(List<String> args, Path currentDirectory) throws IOException {
    var pf = myFallbackMode ? StandardProtocolFamily.INET : StandardProtocolFamily.UNIX;
    var address = getConnectAddress();

    try (var socketChannel = SocketChannel.open(pf); var selector = Selector.open()) {
      socketChannel.configureBlocking(false);

      LOG.debug("connecting to " + address);
      socketChannel.register(selector, SelectionKey.OP_CONNECT);
      if (!socketChannel.connect(address)) {
        if (selector.select(CONNECT_TIMEOUT_MS) == 0) throw new SocketTimeoutException("Timeout: connect");
        socketChannel.finishConnect();
      }
      LOG.debug("... connected");
      socketChannel.register(selector, SelectionKey.OP_READ);

      allowActivation();

      var request = new ArrayList<String>(args.size() + 1);
      request.add(currentDirectory.toString());
      request.addAll(args);
      sendLines(socketChannel, request);

      try {
        if (selector.select(CONNECT_TIMEOUT_MS) == 0) throw new SocketTimeoutException("Timeout: ACK");
        var ack = receiveLines(socketChannel);
        if (!ack.equals(ACK_PACKET)) throw new IOException("Malformed ACK: " + ack);

        var response = receiveLines(socketChannel);
        if (response.size() != 2) throw new IOException("Malformed response: " + response);
        var exitCode = Integer.parseInt(response.get(0));
        var message = response.get(1);
        return new CliResult(exitCode, message.isEmpty() ? null : message);
      }
      catch (EOFException e) {
        LOG.debug(e);
        throw new IOException("Communication interrupted", e);
      }
    }
  }

  private SocketAddress getConnectAddress() throws IOException {
    if (myFallbackMode) {
      var port = 0;
      try { port = Integer.parseInt(Files.readString(myPortFile)); }
      catch (NumberFormatException e) { throw new SocketException("Invalid port; " + e.getMessage()); }
      return new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port);
    }
    else if (myRedirectedPortFile != null) {
      return UnixDomainSocketAddress.of(Files.readString(myPortFile));
    }
    else {
      return UnixDomainSocketAddress.of(myPortFile);
    }
  }

  private void allowActivation() {
    if (OS.CURRENT == OS.Windows) {
      try {
        User32Ex.allowSetForegroundWindow(remotePID());
      }
      catch (Throwable t) {
        LOG.debug(t);
      }
    }
  }

  private void acceptConnections() {
    var channel = (ServerSocketChannel)null;
    while ((channel = myServerChannel) != null) {
      try {
        LOG.debug("accepting connections at " + channel.getLocalAddress());
        var socketChannel = channel.accept();
        LOG.debug("accepted connection " + socketChannel);
        ProcessIOExecutorService.INSTANCE.execute(() -> handleConnection(socketChannel));
      }
      catch (ClosedChannelException e) {
        LOG.debug("channel closed");
        break;
      }
      catch (Throwable t) {
        LOG.error(t);
      }
    }
  }

  private void handleConnection(SocketChannel socketChannel) {
    try (socketChannel) {
      var request = receiveLines(socketChannel);

      sendLines(socketChannel, ACK_PACKET);

      CliResult result;
      try {
        result = myProcessor.apply(request);
      }
      catch (Throwable t) {
        LOG.error(t);
        var error = requireNonNullElse(t.getMessage(), "Unknown error");
        var message = BootstrapBundle.message("bootstrap.error.request.failed", myPid, t.getClass(), error, LoggerFactory.getLogFilePath());
        result = new CliResult(AppExitCodes.ACTIVATE_ERROR, message);
      }

      sendLines(socketChannel, List.of(String.valueOf(result.exitCode()), requireNonNullElse(result.message(), "")));
    }
    catch (IOException e) {
      LOG.warn(e);
    }
  }

  //<editor-fold desc="Helpers">
  private static final class CollectingLogger extends DelegatingLogger<Logger> {
    private List<String> messages = new ArrayList<>();
    private final IdeaLogRecordFormatter formatter = new IdeaLogRecordFormatter(true);
    private final String loggerName;

    private CollectingLogger(Class<?> klass) {
      super(getInstance(klass));
      if (Boolean.getBoolean("ij.dir.lock.debug")) setLevel(LogLevel.DEBUG);
      loggerName = '#' + klass.getName();
    }

    private synchronized String messages() {
      return messages != null ? String.join("\n", messages) : "-";
    }

    private synchronized void reset() {
      messages = null;
    }

    @Override
    public void debug(String message, @Nullable Throwable t) {
      super.debug(message, t);
      log(LogLevel.DEBUG, message, t);
    }

    @Override
    public void info(String message, @Nullable Throwable t) {
      super.info(message, t);
      log(LogLevel.INFO, message, t);
    }

    @Override
    public void warn(String message, @Nullable Throwable t) {
      super.warn(message, t);
      log(LogLevel.WARNING, message, t);
    }

    @Override
    public void error(String message, @Nullable Throwable t, String @NotNull ... details) {
      super.error(message, t, details);
      log(LogLevel.ERROR, message, t);
    }

    private void log(LogLevel level, String message, @Nullable Throwable t) {
      var record = new LogRecord(level.getLevel(), message);
      record.setThrown(t);
      record.setLoggerName(loggerName);
      var logLine = formatter.format(record);
      synchronized (this) {
        if (messages != null) {
          messages.add(logLine);
        }
      }
    }
  }

  @VisibleForTesting
  public @Nullable Path getRedirectedPortFile() {
    return myRedirectedPortFile;
  }

  private long remotePID() throws IOException {
    return Long.parseLong(Files.readString(myLockFile));
  }

  private static String remoteThreadDump(long pid) {
    try {
      var vm = VirtualMachine.attach(String.valueOf(pid));
      try {
        var args = new Object[]{new Object[]{""}};
        var is = (InputStream)vm.getClass().getMethod("remoteDataDump", Object[].class).invoke(vm, args);
        var out = new StringBuilder();
        try (var reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
          var line = "";
          while ((line = reader.readLine()) != null) {
            out.append(line).append("\n");
          }
        }
        return out.toString();
      }
      finally {
        vm.detach();
      }
    }
    catch (Throwable t) {
      return "Cannot collect thread dump: " + t.getClass().getName() + ": " + t.getMessage();
    }
  }

  private static void sendLines(SocketChannel socketChannel, List<String> lines) throws IOException {
    var buffer = ByteBuffer.allocate(BUFFER_LENGTH);
    buffer.putInt(MARKER).putShort((short)0);

    for (var line : lines) {
      var bytes = line.getBytes(StandardCharsets.UTF_8);
      buffer.putShort((short)bytes.length);
      buffer.put(bytes);
    }

    buffer.putShort(4, (short)buffer.position());

    LOG.debug("sending: " + lines + ", bytes:" + buffer.position());
    buffer.flip();
    while (buffer.hasRemaining()) {
      socketChannel.write(buffer);
    }
  }

  private static List<String> receiveLines(SocketChannel socketChannel) throws IOException {
    var buffer = ByteBuffer.allocate(BUFFER_LENGTH);

    buffer.limit(HEADER_LENGTH);
    while (buffer.position() < HEADER_LENGTH) {
      if (socketChannel.read(buffer) < 0) {
        throw new EOFException("Expected " + HEADER_LENGTH + " bytes, got " + buffer.position());
      }
    }
    var marker = buffer.getInt(0);
    if (marker != MARKER) throw new StreamCorruptedException("Invalid marker: 0x" + Integer.toHexString(marker));
    var length = buffer.getShort(4);
    LOG.debug("receiving: " + length + " bytes");
    buffer.limit(length);
    while (buffer.position() < length) {
      if (socketChannel.read(buffer) < 0) {
        throw new EOFException("Expected " + length + " bytes, got " + buffer.position());
      }
    }

    buffer.position(HEADER_LENGTH);
    var lines = new ArrayList<String>();
    while (buffer.hasRemaining()) {
      var lineLength = buffer.getShort();
      if (lineLength > 0) {
        var bytes = new byte[lineLength];
        buffer.get(bytes);
        lines.add(new String(bytes, StandardCharsets.UTF_8));
      }
      else {
        lines.add("");
      }
    }
    return lines;
  }
  //</editor-fold>
}
