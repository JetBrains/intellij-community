// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.impl.local;

import com.intellij.ide.IdeCoreBundle;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.registry.RegistryManager;
import com.intellij.openapi.vfs.local.FileWatcherNotificationSink;
import com.intellij.openapi.vfs.local.PluggableFileWatcher;
import com.intellij.util.system.CpuArch;
import com.intellij.util.system.OS;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.intellij.diagnostic.ControlFlowExceptionsKt.rethrowControlFlowException;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

@ApiStatus.Internal
public final class NewNativeFileWatcherImpl extends PluggableFileWatcher {
  private static final Logger LOG = Logger.getInstance(NewNativeFileWatcherImpl.class);

  private static final String PROPERTY_WATCHER_DISABLED = "idea.fsnotifier.disabled";
  private static final String PROPERTY_WATCHER_EXECUTABLE_PATH = "idea.fsnotifier.library.path";
  private static final int EVENT_PATH_DIRTY = 1;
  private static final int EVENT_RESET = 2;
  private static final int EVENT_RESET_ALL = 3;
  private static final int EVENT_DIRTY_DIRECTORY = 4;
  private static final int PATH_BUFFER_START_SIZE = 4096;

  private FileWatcherNotificationSink myNotificationSink;
  private Path myExecutable;
  private MethodHandle myCreate;
  private MethodHandle mySetRoots;
  private MethodHandle myNextEvent;
  private MethodHandle myRequestStop;
  private MethodHandle myDestroy;
  private volatile MemorySegment myHandle;
  private volatile Thread myEventReader;
  private volatile boolean myOperational;
  private volatile boolean mySettingRoots;
  private volatile boolean myIsShuttingDown;

  @Override
  public void initialize(@NotNull FileWatcherNotificationSink notificationSink) {
    myNotificationSink = notificationSink;
    myExecutable = getExecutable();

    if (isDisabled()) {
      LOG.info("Native file watcher is disabled");
    }
    else if (myExecutable == null) {
      if (
        OS.CURRENT == OS.Windows ||
        OS.CURRENT == OS.macOS ||
        OS.CURRENT == OS.Linux && (CpuArch.isIntel64() || CpuArch.isArm64()) ||
        OS.CURRENT == OS.OHOS
      ) {
        notifyOnFailure(IdeCoreBundle.message("watcher.exe.missing"));
      }
      else {
        notifyOnFailure(IdeCoreBundle.message("watcher.exe.unsupported"));
      }
      NativeFileWatcherCollector.cannotStart();
    }
    else {
      try {
        startNativeWatcher();
        LOG.info("Native file watcher is operational.");
      }
      catch (IOException e) {
        LOG.warn(e.getMessage());
        notifyOnFailure(IdeCoreBundle.message("watcher.failed.to.start"));
        NativeFileWatcherCollector.cannotStart();
      }
    }
  }

  @Override
  public void dispose() {
    myIsShuttingDown = true;

    try {
      stopNativeWatcher();
    }
    catch (InterruptedException e) {
      LOG.warn(e);
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public boolean isOperational() {
    return myOperational;
  }

  @Override
  public boolean isSettingRoots() {
    return mySettingRoots;
  }

  @Override
  public void setWatchRoots(@NotNull List<String> recursive, @NotNull List<String> flat, boolean shuttingDown) {
    if (shuttingDown) return;

    var handle = myHandle;
    if (handle == null) return;

    mySettingRoots = true;
    var recursiveCopy = recursive;
    var flatCopy = flat;

    try (var arena = Arena.ofConfined()) {
      var manualWatchRoots = new ArrayList<String>();
      if (OS.CURRENT == OS.Windows) {
        recursive = WatchRootsUtil.screenUncRoots(recursive, manualWatchRoots);
        flat = WatchRootsUtil.screenUncRoots(flat, manualWatchRoots);
      }
      var recursiveNative = toNativeRoots(arena, recursive);
      var recursiveManual = allocateManualRootBitmap(arena, recursive.size());
      var flatNative = toNativeRoots(arena, flat);
      var flatManual = allocateManualRootBitmap(arena, flat.size());
      var result = (long)mySetRoots.invokeExact(
        handle, recursiveNative, (long)recursive.size(), flatNative, (long)flat.size(),
        recursiveManual, flatManual
      );
      if (result != 0) {
        throw new IOException("Native file watcher rejected watch roots");
      }
      for (int i = 0; i < recursive.size(); i++) {
        if (isManualRoot(recursiveManual, i)) manualWatchRoots.add(recursive.get(i));
      }
      for (int i = 0; i < flat.size(); i++) {
        if (isManualRoot(flatManual, i)) manualWatchRoots.add(flat.get(i));
      }
      myNotificationSink.notifyManualWatchRoots(this, manualWatchRoots);
    }
    catch (Throwable e) {
      rethrowControlFlowException(e);
      LOG.warn("Failed to set native file watcher roots", e);
      var allRoots = new ArrayList<String>(recursiveCopy.size() + flatCopy.size());
      allRoots.addAll(recursiveCopy);
      allRoots.addAll(flatCopy);
      myNotificationSink.notifyManualWatchRoots(this, allRoots);
    }
    finally {
      mySettingRoots = false;
    }
  }

  /* internal stuff */

  private static boolean isDisabled() {
    if (Boolean.getBoolean(PROPERTY_WATCHER_DISABLED)) return true;
    if (!RegistryManager.getInstance().is("vfs.new.fsnotifier.implementation")) return true;
    var app = ApplicationManager.getApplication();
    return app.isCommandLine() || app.isUnitTestMode();
  }

  private static @Nullable Path getExecutable() {
    var customPath = System.getProperty(PROPERTY_WATCHER_EXECUTABLE_PATH);
    if (customPath != null) {
      LOG.info("custom path: " + customPath);
      var customFile = PathManager.findBinFile(customPath);
      if (customFile != null) return customFile;
      customFile = Path.of(customPath);
      if (Files.isRegularFile(customFile)) return customFile;
      return null;
    }
    else {
      return PathManager.findBinFile(System.mapLibraryName("fsnotifier"));
    }
  }

  private void notifyOnFailure(@NlsContexts.NotificationContent String cause) {
    myNotificationSink.notifyUserOnFailure(cause, null);
  }

  private void startNativeWatcher() throws IOException {
    if (myHandle != null) return;
    if (myExecutable == null) throw new IOException("Native file watcher library is unavailable");

    if (myDestroy == null) {
      loadLibrary();
    }

    try {
      var handle = (MemorySegment)myCreate.invokeExact();
      if (handle.address() == 0) throw new IOException("Failed to create native file watcher");
      myIsShuttingDown = false;
      myHandle = handle;
      myOperational = true;
      var eventReader = new Thread(() -> readEvents(handle), "Native file watcher event reader");
      eventReader.setDaemon(true);
      myEventReader = eventReader;
      eventReader.start();
    }
    catch (IOException e) {
      throw e;
    }
    catch (Throwable e) {
      rethrowControlFlowException(e);
      throw new IOException("Failed to start native file watcher", e);
    }
  }

  private void loadLibrary() throws IOException {
    try {
      var linker = Linker.nativeLinker();
      var symbols = SymbolLookup.libraryLookup(myExecutable, Arena.global());
      myCreate = linker.downcallHandle(symbols.findOrThrow("fsw_create"), FunctionDescriptor.of(ADDRESS));
      mySetRoots = linker.downcallHandle(symbols.findOrThrow("fsw_set_roots_bitmap"), FunctionDescriptor.of(
        JAVA_LONG, ADDRESS, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS, ADDRESS)
      );
      myNextEvent = linker.downcallHandle(symbols.findOrThrow("fsw_next_event"), FunctionDescriptor.of(
        JAVA_LONG, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG)
      );
      myRequestStop = linker.downcallHandle(symbols.findOrThrow("fsw_request_stop"), FunctionDescriptor.ofVoid(ADDRESS));
      myDestroy = linker.downcallHandle(symbols.findOrThrow("fsw_destroy"), FunctionDescriptor.ofVoid(ADDRESS));
    }
    catch (Throwable e) {
      rethrowControlFlowException(e);
      throw new IOException("Failed to load native file watcher library", e);
    }
  }

  private void stopNativeWatcher() throws InterruptedException {
    var handle = myHandle;
    if (handle == null) return;

    try {
      myRequestStop.invokeExact(handle);
    }
    catch (Throwable e) {
      rethrowControlFlowException(e);
      throw new IllegalStateException("Failed to stop native file watcher", e);
    }
    myOperational = false;
    myHandle = null;

    var eventReader = myEventReader;
    myEventReader = null;
    var interrupted = false;
    if (eventReader != null) {
      while (eventReader.isAlive()) {
        try {
          eventReader.join();
        }
        catch (InterruptedException e) {
          interrupted = true;
        }
      }
    }

    try {
      myDestroy.invokeExact(handle);
    }
    catch (Throwable e) {
      rethrowControlFlowException(e);
      throw new IllegalStateException("Failed to destroy native file watcher", e);
    }
    if (interrupted) {
      Thread.currentThread().interrupt();
      throw new InterruptedException("Interrupted while stopping native file watcher");
    }
  }

  private void readEvents(MemorySegment handle) {
    try (var arena = Arena.ofConfined()) {
      var eventType = arena.allocate(JAVA_BYTE);
      var eventPath = arena.allocate(PATH_BUFFER_START_SIZE);

      while (true) {
        var pathLength = (long)myNextEvent.invokeExact(handle, eventType, eventPath, eventPath.byteSize());
        if (pathLength < 0) throw new IllegalStateException("fsw_next_event() failed");
        if (pathLength > eventPath.byteSize()) {
          eventPath = arena.allocate(pathLength);
          continue;
        }

        var path = new String(eventPath.asSlice(0, pathLength).toArray(JAVA_BYTE), StandardCharsets.UTF_8);
        switch (eventType.get(JAVA_BYTE, 0)) {
          case EVENT_PATH_DIRTY -> myNotificationSink.notifyPathCreatedOrDeleted(path);
          case EVENT_RESET -> myNotificationSink.notifyDirtyPathRecursive(path);
          case EVENT_RESET_ALL -> myNotificationSink.notifyReset(null);
          case EVENT_DIRTY_DIRECTORY -> myNotificationSink.notifyDirtyDirectory(path);
          default -> LOG.error("Unexpected event from native file watcher: " + eventType.get(JAVA_BYTE, 0));
        }
      }
    }
    catch (Throwable e) {
      rethrowControlFlowException(e);
      myOperational = false;
      if (!myIsShuttingDown) {
        LOG.warn("Native file watcher event reader failed", e);
        notifyOnFailure(IdeCoreBundle.message("watcher.gave.up"));
        NativeFileWatcherCollector.givenUp();
      }
    }
  }

  private static MemorySegment toNativeRoots(Arena arena, List<String> roots) {
    if (roots.isEmpty()) return MemorySegment.NULL;
    var nativeRoots = arena.allocate(ADDRESS, roots.size());
    for (int i = 0; i < roots.size(); i++) {
      nativeRoots.setAtIndex(ADDRESS, i, arena.allocateFrom(roots.get(i), StandardCharsets.UTF_8));
    }
    return nativeRoots;
  }

  private static MemorySegment allocateManualRootBitmap(Arena arena, int rootCount) {
    return rootCount == 0 ? MemorySegment.NULL : arena.allocate(JAVA_BYTE, (rootCount + 7L) / 8);
  }

  private static boolean isManualRoot(MemorySegment bitmap, int index) {
    return (bitmap.get(JAVA_BYTE, index / 8) & (1 << (index % 8))) != 0;
  }

  //<editor-fold desc="Test stuff.">
  @TestOnly
  @Override
  public void startup() throws IOException {
    var app = ApplicationManager.getApplication();
    if (app == null || !app.isUnitTestMode()) throw new IllegalStateException();
    if (!RegistryManager.getInstance().is("vfs.new.fsnotifier.implementation")) return;

    if (myExecutable == null) {
      initialize(myNotificationSink);
    }

    startNativeWatcher();
  }

  @TestOnly
  @Override
  public void shutdown() throws InterruptedException {
    var app = ApplicationManager.getApplication();
    if (app == null || !app.isUnitTestMode()) throw new IllegalStateException();
    if (!RegistryManager.getInstance().is("vfs.new.fsnotifier.implementation")) return;

    myIsShuttingDown = true;
    stopNativeWatcher();
  }
  //</editor-fold>
}
