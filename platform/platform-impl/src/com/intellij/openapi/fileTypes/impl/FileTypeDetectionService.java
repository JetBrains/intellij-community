// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileTypes.impl;

import com.intellij.ide.scratch.ScratchUtil;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.extensions.impl.ExtensionComponentAdapter;
import com.intellij.openapi.extensions.impl.ExtensionPointImpl;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.impl.LoadTextUtil;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeRegistry;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.fileTypes.UnknownFileType;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.io.ByteArraySequence;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.io.FileUtilRt;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.util.text.StringUtilRt;
import com.intellij.openapi.vfs.AsyncFileListener;
import com.intellij.openapi.vfs.DiskQueryRelay;
import com.intellij.openapi.vfs.VFileProperty;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileWithId;
import com.intellij.openapi.vfs.newvfs.FileAttribute;
import com.intellij.openapi.vfs.newvfs.FileSystemInterface;
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.util.ArrayUtil;
import com.intellij.util.BitUtil;
import com.intellij.util.FileContentUtilCore;
import com.intellij.util.ObjectUtils;
import com.intellij.util.ReflectionUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.concurrency.AppJavaExecutorUtil;
import com.intellij.util.concurrency.CoroutineDispatcherBackedExecutor;
import com.intellij.util.containers.ConcurrentPackedBitsArray;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.HashSetQueue;
import com.intellij.util.xmlb.Constants;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.JobKt;
import org.jdom.Element;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.VisibleForTesting;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static com.intellij.util.SystemProperties.getBooleanProperty;

@ApiStatus.Internal
public final class FileTypeDetectionService {
  private static final Logger LOG = Logger.getInstance(FileTypeDetectionService.class);

  private static final boolean LOG_ACCESSED_FILES = getBooleanProperty("com.intellij.openapi.fileTypes.impl.FileTypeManagerImpl.LOG_ACCESSED_FILES", false);

  // cached auto-detected file type. If the file was auto-detected as plain text or binary
  // then the value is null and AUTO_DETECTED_* flags stored in packedFlags are used instead.
  private static final Key<String> DETECTED_FROM_CONTENT_FILE_TYPE_KEY = Key.create("DETECTED_FROM_CONTENT_FILE_TYPE_KEY");

  // these flags are stored in 'packedFlags' as chunks of four bits
  private static final byte AUTO_DETECTED_AS_TEXT_MASK = 1;        // set if the file was auto-detected as text
  private static final byte AUTO_DETECTED_AS_BINARY_MASK = 1<<1;   // set if the file was auto-detected as binary
  // set if auto-detection was performed for this file.
  // if some detector returned some custom file type, it's stored in DETECTED_FROM_CONTENT_FILE_TYPE_KEY file key.
  // otherwise, if auto-detected as text or binary, the result is stored in AUTO_DETECTED_AS_TEXT_MASK|AUTO_DETECTED_AS_BINARY_MASK bits
  private static final byte AUTO_DETECT_WAS_RUN_MASK = 1<<2;
  private static final byte ATTRIBUTES_WERE_LOADED_MASK = 1<<3;    // set if AUTO_* bits above were loaded from the file persistent attributes and saved to packedFlags

  private static final String FILE_TYPE_DETECTORS_PROPERTY = "fileTypeDetectors";
  private static final String FILE_TYPE_CHANGED_COUNTER_PROPERTY = "fileTypeChangedCounter";
  private static final FileAttribute AUTO_DETECTED_CACHE_INITIAL_ATTRIBUTE =
    new FileAttribute("AUTO_DETECTION_CACHE_ATTRIBUTE",
                      PropertiesComponent.getInstance().getInt(FILE_TYPE_CHANGED_COUNTER_PROPERTY, 0), true);

  private static final int CHUNK_SIZE = 10;
  private static final int OUR_MAX_FILE_SIZE_TO_LOG = 512;

  private final boolean allowDetectionByContent = getBooleanProperty("com.intellij.openapi.fileTypes.impl.FileTypeDetectionService.allowDetectionByContent", true);
  private final AtomicInteger counterAutoDetect = new AtomicInteger();
  private final AtomicLong elapsedAutoDetect = new AtomicLong();

  private boolean RE_DETECT_ASYNC = !ApplicationManager.getApplication().isUnitTestMode();
  private final CoroutineDispatcherBackedExecutor reDetectExecutor;
  private final HashSetQueue<VirtualFile> filesToRedetect = new HashSetQueue<>();

  private volatile FileAttribute autoDetectedAttribute;
  private final AtomicInteger fileTypeChangedCount;
  private final ConcurrentPackedBitsArray packedFlags = ConcurrentPackedBitsArray.create(4);

  private int cachedDetectFileBufferSize = -1;
  /**
   * The files that a VFS event batch changes now.
   * Their cached file type describes the old content, and their re-detection is not in the queue yet.
   * The value is the file type that the service detected for the file during the batch.
   */
  private final Map<VirtualFile, DetectedFileType> filesInVfsChange = new ConcurrentHashMap<>();
  private final FileTypeManagerImpl myFileTypeManager;
  private final CoroutineScope scope;

  FileTypeDetectionService(@NotNull FileTypeManagerImpl fileTypeManager, @NotNull CoroutineScope coroutineScope) {
    myFileTypeManager = fileTypeManager;
    scope = coroutineScope;

    JobKt.getJob(coroutineScope.getCoroutineContext()).invokeOnCompletion(_ -> {
      LOG.info(String.format("%s auto-detected files. Detection took %s ms", counterAutoDetect, elapsedAutoDetect));
      return null;
    });

    fileTypeChangedCount = new AtomicInteger(AUTO_DETECTED_CACHE_INITIAL_ATTRIBUTE.getVersion());
    autoDetectedAttribute = AUTO_DETECTED_CACHE_INITIAL_ATTRIBUTE;

    FileTypeRegistry.FileTypeDetector.EP_NAME.addChangeListener(coroutineScope, () -> {
      cachedDetectFileBufferSize = -1;
      onDetectorListChange();
    });

    List<String> prevDetectors = PropertiesComponent.getInstance().getList(FILE_TYPE_DETECTORS_PROPERTY);
    if (!Objects.equals(prevDetectors, getDetectorListString())) {
      onDetectorListChange();
    }
    reDetectExecutor = AppJavaExecutorUtil.createBoundedTaskExecutor("FileTypeManager Redetect", coroutineScope);
  }

  @ApiStatus.Internal
  @VisibleForTesting
  public @Nullable AsyncFileListener.ChangeApplier prepareChange(@NotNull List<? extends @NotNull VFileEvent> events) {
    Collection<VirtualFile> files = ContainerUtil.map2SetNotNull(events, event -> {
      if (event instanceof VFileContentChangeEvent changeEvent) {
        VirtualFile file = changeEvent.getFile();
        if (changeEvent.getOldLength() == 0) {
          // when something is written to the empty file, clear the file detection-from-content cache, because the file type can change from Unknown to e.g., Text
          file.putUserData(DETECTED_FROM_CONTENT_FILE_TYPE_KEY, null);
        }
      }
      ProgressManager.checkCanceled();
      VirtualFile file = event instanceof VFileCreateEvent /* avoid expensive find child here */
                         || isReparseEvent(event)
                         || event instanceof VFileDeleteEvent // no sense in re-detecting deleted file
                         ? null : event.getFile();
      VirtualFile filtered = file != null && wasAutoDetectedBefore(file) && isDetectable(file) ? file : null;
      if (toLog()) {
        log("F: after() VFS event " + event +
            "; filtered file: " + filtered + " (file: " + file + ") " +
            "; wasAutoDetectedBefore(file): " + (file == null ? null : wasAutoDetectedBefore(file)) +
            "; isDetectable(file): " + (file == null ? null : isDetectable(file)) +
            "; file.getLength(): " + (file == null ? null : file.isDirectory() ? "-" : file.getLength()) +
            "; file.isValid(): " + (file == null ? null : file.isValid()) +
            "; file.is(VFileProperty.SPECIAL): " + (file == null ? null : file.is(VFileProperty.SPECIAL)) +
            "; packedFlags.get(id): " + (file instanceof VirtualFileWithId ? readableFlags(packedFlags.get(((VirtualFileWithId)file).getId())) : null) +
            "; file.getFileSystem():" + (file == null ? null : file.getFileSystem()) + ")");
      }
      return filtered;
    });
    if (toLog()) {
      log("F: after() VFS events: " + events + "; files: " + files);
    }
    ProgressManager.checkCanceled();
    if (!files.isEmpty() && RE_DETECT_ASYNC) {
      if (toLog()) {
        log("F: after() queued to redetect: " + files);
      }

      for (VirtualFile file : files) {
        finishRedetectionIfEnqueued(file);
      }

      return new AsyncFileListener.ChangeApplier() {
        @Override
        public void beforeVfsChange() {
          for (VirtualFile file : files) {
            filesInVfsChange.put(file, DetectedFileType.NONE);
          }
        }

        @Override
        public void afterVfsChange() {
          try {
            synchronized (filesToRedetect) {
              if (filesToRedetect.addAll(files)) {
                awakeReDetectExecutor();
              }
            }
          }
          finally {
            filesInVfsChange.keySet().removeAll(files);
          }
        }
      };
    }
    return null;
  }

  private static boolean isReparseEvent(@NotNull VFileEvent event) {
    return event instanceof VFilePropertyChangeEvent && FileContentUtilCore.FORCE_RELOAD_REQUESTOR.equals(event.getRequestor());
  }

  private boolean toLog() {
    return myFileTypeManager.toLog();
  }

  private void log(String s) {
    myFileTypeManager.log(s);
  }

  @NotNull
  FileType getOrDetectFromContent(@NotNull VirtualFile file, byte @Nullable [] content, @Nullable FileType fileTypeByName) {
    if (!allowDetectionByContent || !isDetectable(file)) {
      if (fileTypeByName == DetectedByContentFileType.INSTANCE) {
        // allow opening empty file in IDEA's editor
        return DetectedByContentFileType.INSTANCE;
      }
      if (ScratchUtil.isScratch(file)) {
        return PlainTextFileType.INSTANCE;
      }
      return UnknownFileType.INSTANCE;
    }

    DetectedFileType detected = filesInVfsChange.get(file);
    if (detected != null) {
      return detectDuringVfsChange(file, content, fileTypeByName, detected);
    }

    finishRedetectionIfEnqueued(file);

    if (file instanceof VirtualFileWithId) {
      int id = ((VirtualFileWithId)file).getId();

      long flags = packedFlags.get(id);
      if (!BitUtil.isSet(flags, ATTRIBUTES_WERE_LOADED_MASK)) {
        flags = readFlagsFromCache(file);
        flags = BitUtil.set(flags, ATTRIBUTES_WERE_LOADED_MASK, true);

        packedFlags.set(id, flags);
        if (toLog()) {
          log("F: getOrDetectFromContent(" + file.getName() + "): readFlagsFromCache() = " + readableFlags(flags));
        }
      }
      boolean autoDetectWasRun = BitUtil.isSet(flags, AUTO_DETECT_WAS_RUN_MASK);
      if (autoDetectWasRun) {
        FileType type = textOrBinaryFromCachedFlags(flags);
        if (toLog()) {
          log("F: getOrDetectFromContent(" + file.getName() + "):" +
              " cached type = " + (type==null?null:type.getName()) +
              "; packedFlags.get(id):" + readableFlags(flags) +
              "; getUserData(DETECTED_FROM_CONTENT_FILE_TYPE_KEY): " + file.getUserData(DETECTED_FROM_CONTENT_FILE_TYPE_KEY));
        }
        if (type != null) {
          return preferDetectedByContent(type, fileTypeByName);
        }
      }
    }
    FileType fileType = getFileTypeDetectedFromContent(file);
    if (toLog()) {
      log("F: getOrDetectFromContent(" + file.getName() + "): " +
          "getUserData(DETECTED_FROM_CONTENT_FILE_TYPE_KEY) = " + (fileType == null ? null : fileType.getName()));
    }
    if (fileType == null || fileType == DetectedByContentFileType.INSTANCE) {
      // run autodetection
      try {
        fileType = detectFromContentAndCache(file, content, fileTypeByName);
      }
      catch (IOException e) {
        fileType = UnknownFileType.INSTANCE;
      }
    }

    if (toLog()) {
      log("F: getOrDetectFromContent(" + file.getName() + "): getFileType after detect run = " + fileType.getName());
    }

    return fileType;
  }

  private @NotNull FileType detectDuringVfsChange(@NotNull VirtualFile file,
                                                 byte @Nullable [] content,
                                                 @Nullable FileType fileTypeByName,
                                                 @NotNull DetectedFileType known) {
    // a file outside the persistent VFS can have no modification stamp
    boolean canRemember = content == null && file instanceof VirtualFileWithId;
    long modificationStamp = canRemember ? file.getModificationStamp() : -1;
    String fileName = canRemember ? file.getName() : null;
    FileType knownType = known.fileType();
    boolean isUnchanged = known.modificationStamp() == modificationStamp && Objects.equals(known.fileName(), fileName);
    if (canRemember && knownType != null && isUnchanged) {
      return knownType;
    }
    try {
      FileType fileType = detectFromContent(file, getFirstBytes(file, content), fileTypeByName, true);
      if (canRemember) {
        // adds nothing when VFS event is already over
        filesInVfsChange.replace(file, known, new DetectedFileType(modificationStamp, fileName, fileType));
      }
      return fileType;
    }
    catch (IOException e) {
      return UnknownFileType.INSTANCE;
    }
  }

  /**
   * The file type of a file in a VFS change. It is valid while the file keeps the content and the name.
   */
  private record DetectedFileType(long modificationStamp, @Nullable String fileName, @Nullable FileType fileType) {
    static final DetectedFileType NONE = new DetectedFileType(-1, null, null);
  }

  private static FileType preferDetectedByContent(@NotNull FileType fromContent, @Nullable FileType fileTypeByName) {
    return fromContent == PlainTextFileType.INSTANCE && fileTypeByName == DetectedByContentFileType.INSTANCE
           ? DetectedByContentFileType.INSTANCE : fromContent;
  }

  void loadState(@NotNull Element state) {
    String fileTypeChangedCounterStr = null;
    for (Element element : state.getChildren()) {
      if (element.getName().equals("setting") && FILE_TYPE_CHANGED_COUNTER_PROPERTY.equals(element.getAttributeValue(Constants.NAME))) {
        fileTypeChangedCounterStr = element.getAttributeValue(Constants.VALUE);
        break;
      }
    }
    if (fileTypeChangedCounterStr != null) {
      int storedCounter = StringUtilRt.parseInt(fileTypeChangedCounterStr, 0);
      updateFileTypeChangedCount(storedCounter-fileTypeChangedCount.get());
    }
  }

  private void updateFileTypeChangedCount(int countDelta) {
    int newValue = fileTypeChangedCount.addAndGet(countDelta);
    autoDetectedAttribute = autoDetectedAttribute.newVersion(newValue);
    PropertiesComponent.getInstance().setValue(FILE_TYPE_CHANGED_COUNTER_PROPERTY, Integer.toString(newValue));
  }

  void clearCaches() {
    packedFlags.clear();
    clearPersistentAttributes();
    if (toLog()) {
      log("F: clearCaches()");
    }
  }

  private void onDetectorListChange() {
    clearCaches();
    PropertiesComponent.getInstance().setList(FILE_TYPE_DETECTORS_PROPERTY, getDetectorListString());
  }

  private static @NotNull List<String> getDetectorListString() {
    ExtensionPointImpl<FileTypeRegistry.@NotNull FileTypeDetector> ep =
      (ExtensionPointImpl<FileTypeRegistry.@NotNull FileTypeDetector>)FileTypeRegistry.FileTypeDetector.EP_NAME.getPoint();
    int size = ep.size();
    if (size == 0) {
      return Collections.emptyList();
    }

    List<String> result = new ArrayList<>(size);
    for (ExtensionComponentAdapter adapter : ep.getSortedAdapters()) {
      result.add(adapter.getAssignableToClassName());
    }
    return result;
  }

  static boolean isDetectable(@NotNull VirtualFile file) {
    return !file.isDirectory()
           && file.isValid()
           && !file.is(VFileProperty.SPECIAL)
           && (file.getFileSystem() instanceof FileSystemInterface || file instanceof LightVirtualFile);
  }

  // read auto-detection flags from the persistent FS file attributes. If file attributes are absent, return 0 for flags
  // returns three bits value for AUTO_DETECTED_AS_TEXT_MASK, AUTO_DETECTED_AS_BINARY_MASK and AUTO_DETECT_WAS_RUN_MASK bits
  private byte readFlagsFromCache(@NotNull VirtualFile file) {
    boolean wasAutoDetectRun = false;
    byte status = 0;
    try (DataInputStream stream = autoDetectedAttribute.readFileAttribute(file)) {
      status = stream == null ? 0 : stream.readByte();
      wasAutoDetectRun = stream != null;
    }
    catch (IOException ignored) {

    }
    status = BitUtil.set(status, AUTO_DETECT_WAS_RUN_MASK, wasAutoDetectRun);

    return (byte)(status & (AUTO_DETECTED_AS_TEXT_MASK | AUTO_DETECTED_AS_BINARY_MASK | AUTO_DETECT_WAS_RUN_MASK));
  }

  // store auto-detection flags to the persistent FS file attributes
  // writes AUTO_DETECTED_AS_TEXT_MASK, AUTO_DETECTED_AS_BINARY_MASK bits only
  private void writeFlagsToCache(@NotNull VirtualFile file, int flags) {
    try (DataOutputStream stream = autoDetectedAttribute.writeFileAttribute(file)) {
      stream.writeByte(flags & (AUTO_DETECTED_AS_TEXT_MASK | AUTO_DETECTED_AS_BINARY_MASK));
    }
    catch (IOException e) {
      LOG.error(e);
    }
  }


  private void clearPersistentAttributes() {
    updateFileTypeChangedCount(1);
    if (toLog()) {
      log("F: clearPersistentAttributes()");
    }
  }

  private void cacheAutoDetectedFileType(@NotNull VirtualFile file, @Nullable("null means clear the cache") FileType fileType) {
    boolean wasAutodetectedAsText = fileType == PlainTextFileType.INSTANCE;
    boolean wasAutodetectedAsBinary = fileType == UnknownFileType.INSTANCE;

    int flags = BitUtil.set(0, AUTO_DETECTED_AS_TEXT_MASK, wasAutodetectedAsText);
    flags = BitUtil.set(flags, AUTO_DETECTED_AS_BINARY_MASK, wasAutodetectedAsBinary);
    if (file instanceof VirtualFileWithId) {
      int id = ((VirtualFileWithId)file).getId();
      flags = BitUtil.set(flags, AUTO_DETECT_WAS_RUN_MASK, true);
      flags = BitUtil.set(flags, ATTRIBUTES_WERE_LOADED_MASK, true);

      long oldFlags = packedFlags.get(id);
      if (oldFlags != flags) {
        packedFlags.set(id, flags);
        writeFlagsToCache(file, flags);
      }

      if (wasAutodetectedAsText || wasAutodetectedAsBinary) {
        file.putUserData(DETECTED_FROM_CONTENT_FILE_TYPE_KEY, null);
        if (toLog()) {
          log("F: cacheAutoDetectedFileType("+file.getName()+") " +
              "cached to " + fileType +
              " flags = "+ readableFlags(flags)+
              "; getUserData(DETECTED_FROM_CONTENT_FILE_TYPE_KEY): "+file.getUserData(DETECTED_FROM_CONTENT_FILE_TYPE_KEY));
        }
        return;
      }
    }
    file.putUserData(DETECTED_FROM_CONTENT_FILE_TYPE_KEY, fileType == null ? null : fileType.getName());
    if (toLog()) {
      log("F: cacheAutoDetectedFileType("+file.getName()+") " +
          "cached to " + fileType +
          " flags = "+ readableFlags(flags)+
          "; getUserData(DETECTED_FROM_CONTENT_FILE_TYPE_KEY): "+file.getUserData(DETECTED_FROM_CONTENT_FILE_TYPE_KEY));
    }
  }

  @ApiStatus.Internal
  public void clearDetectedFromContentData(@NotNull VirtualFile file) {
    file.putUserData(DETECTED_FROM_CONTENT_FILE_TYPE_KEY, null);
  }
  private void awakeReDetectExecutor() {
    reDetectExecutor.execute(() -> {
      List<VirtualFile> files = new ArrayList<>(CHUNK_SIZE);
      synchronized (filesToRedetect) {
        for (int i = 0; i < CHUNK_SIZE; i++) {
          VirtualFile file = filesToRedetect.poll();
          if (file == null) break;
          files.add(file);
        }
      }
      if (files.size() == CHUNK_SIZE) {
        awakeReDetectExecutor();
      }
      ProgressManager.getInstance().executeNonCancelableSection(() -> reDetect(files));
    });
  }

  private void finishRedetectionIfEnqueued(@NotNull VirtualFile file) {
    ProgressManager.checkCanceled();
    boolean submitted;
    synchronized (filesToRedetect) {
      submitted = filesToRedetect.remove(file);
    }
    if (submitted) {
      try {
        reDetect(Collections.singleton(file));
      }
      catch (ProcessCanceledException e) {
        synchronized (filesToRedetect) {
          filesToRedetect.offer(file);
        }
        throw e;
      }
    }
  }

  private @Nullable FileType getFileTypeDetectedFromContent(@NotNull VirtualFile file) {
    String fileTypeName = file.getUserData(DETECTED_FROM_CONTENT_FILE_TYPE_KEY);
    return fileTypeName == null ? null : myFileTypeManager.findFileTypeByName(fileTypeName);
  }

  private void reDetect(@NotNull Collection<? extends VirtualFile> files) {
    if (files.isEmpty()) return;
    List<VirtualFile> changed = new ArrayList<>();
    List<VirtualFile> crashed = new ArrayList<>();
    for (VirtualFile file : files) {
      if (toLog()) {
        log("F: reDetect(" + file.getName() + ") " + file.getName());
      }
      int id = file instanceof VirtualFileWithId ? ((VirtualFileWithId)file).getId() : -1;
      long flags = id == -1 ? 0 : packedFlags.get(id);

      FileType before = ObjectUtils.notNull(textOrBinaryFromCachedFlags(flags),
                                            ObjectUtils.notNull(getFileTypeDetectedFromContent(file), PlainTextFileType.INSTANCE));
      FileType after = myFileTypeManager.getByFile(file);

      if (toLog()) {
        log("F: reDetect(" + file.getName() + ") prepare to redetect. flags: " + readableFlags(flags) +
            "; beforeType: " + before.getName() + "; afterByFileType: " + (after == null ? null : after.getName()));
      }

      if (after == null || after == DetectedByContentFileType.INSTANCE) {
        try {
          after = detectFromContentAndCache(file, null, after);
        }
        catch (IOException e) {
          crashed.add(file);
          if (toLog()) {
            log("F: reDetect(" + file.getName() + ") " + "before: " + before.getName() + "; after: crashed with " + e.getMessage() +
                "; now getFileType()=" + file.getFileType().getName() +
                "; getUserData(DETECTED_FROM_CONTENT_FILE_TYPE_KEY): " + file.getUserData(DETECTED_FROM_CONTENT_FILE_TYPE_KEY));
          }
          continue;
        }
      }
      else {
        // back to standard file type
        // detected by conventional methods, no need to run detect-from-content
        file.putUserData(DETECTED_FROM_CONTENT_FILE_TYPE_KEY, null);
        flags = 0;
        if (id != -1) {
          packedFlags.set(id, flags);
        }
      }
      if (toLog()) {
        log("F: reDetect(" + file.getName() + ") before: " + before.getName() + "; after: " + after.getName() +
            "; now getFileType()=" + file.getFileType().getName() + "; getUserData(DETECTED_FROM_CONTENT_FILE_TYPE_KEY): " +
            file.getUserData(DETECTED_FROM_CONTENT_FILE_TYPE_KEY));
      }

      if (before != after) {
        changed.add(file);
      }
    }
    if (!changed.isEmpty()) {
      reparseLater(changed);
    }
    if (!crashed.isEmpty()) {
      // do not re-scan locked or invalid files too often to avoid constant disk thrashing if that condition is permanent
      AppExecutorUtil.getAppScheduledExecutorService().schedule(() -> reparseLater(crashed), 10, TimeUnit.SECONDS);
    }
  }

  @VisibleForTesting
  public boolean wasAutoDetectedBefore(@NotNull VirtualFile file) {
    if (file.getUserData(DETECTED_FROM_CONTENT_FILE_TYPE_KEY) != null) {
      return true;
    }
    if (file instanceof VirtualFileWithId) {
      int id = ((VirtualFileWithId)file).getId();
      // do not re-detect binary files
      return (packedFlags.get(id) & (AUTO_DETECT_WAS_RUN_MASK | AUTO_DETECTED_AS_BINARY_MASK)) == AUTO_DETECT_WAS_RUN_MASK;
    }
    return false;
  }

  private @NotNull FileType detectFromContentAndCache(@NotNull VirtualFile file, byte @Nullable [] content, @Nullable FileType fileTypeByName) throws IOException {
    long start = System.currentTimeMillis();
    boolean saveDetectedSeparators = true;
    if (content == null) {
      Document document = FileDocumentManager.getInstance().getCachedDocument(file);
      if (document != null && file.isCharsetSet()) {
        content = document.getText().getBytes(file.getCharset());
        // separators already detected, since the Document is live. Detecting them again would reset them to LF (because document normalizes line separators to \n)
        saveDetectedSeparators = false;
      }
    }

    ByteArraySequence bytes = getFirstBytes(file, content);
    FileType fileType = detectFromContent(file, bytes, fileTypeByName, saveDetectedSeparators);
    cacheAutoDetectedFileType(file, fileType);
    counterAutoDetect.incrementAndGet();
    long elapsed = System.currentTimeMillis() - start;
    elapsedAutoDetect.addAndGet(elapsed);

    return fileType;
  }

  private int readSafely(@NotNull InputStream stream, byte @NotNull [] buffer, int length) throws IOException {
    int n = stream.read(buffer, 0, length);
    if (n <= 0) {
      // maybe locked because someone else is writing to it
      if (toLog()) {
        log("F: readSafely(): inputStream.read(" +length+ ") returned "+n+"; retrying. stream="+ streamInfo(stream));
      }
      n = stream.read(buffer, 0, length);
      if (toLog()) {
        log("F: readSafely(): 2nd inputStream.read(" +length+ ") returned "+n+"; stream="+ streamInfo(stream));
      }
    }
    return n;
  }

  private @NotNull FileType detectFromContent(@NotNull VirtualFile file, @NotNull ByteArraySequence bytes, @Nullable FileType fileTypeByName,
                                              boolean saveDetectedSeparators) throws IOException {
    List<FileTypeRegistry.FileTypeDetector> detectors = FileTypeRegistry.FileTypeDetector.EP_NAME.getExtensionList();
    // use PlainTextFileType because it doesn't supply its own charset detector
    // help set charset in the process to avoid double charset detection from content
    FileType fileType = LoadTextUtil.processTextFromBinaryPresentationOrNull(bytes,
                                                                             file, saveDetectedSeparators, true,
                                                                             PlainTextFileType.INSTANCE, (@Nullable CharSequence text) -> {
        if (toLog()) {
          log("F: detectFromContentAndCache.processFirstBytes(" + file.getName() + "): bytes length=" + bytes.length() +
              "; isText=" + (text != null) + "; text='" + (text == null ? null : StringUtil.first(text, 100, true)) + "'" +
              ", detectors=" + detectors);
        }
        FileType detected = null;
        for (FileTypeRegistry.FileTypeDetector detector : detectors) {
          try {
            detected = detector.detect(file, bytes, text);
          }
          catch (ProcessCanceledException e) {
            LOG.error("Detector " + detector + " (" + detector.getClass() + ") threw PCE. Bad detector, bad!", new RuntimeException(e));
          }
          catch (Exception e) {
            LOG.error("Detector " + detector + " (" + detector.getClass() + ") exception occurred:", e);
          }
          if (detected != null) {
            if (toLog()) {
              log("F: detectFromContentAndCache.processFirstBytes(" + file.getName() + "): " +
                  "detector " + detector + " type as " + detected.getName());
            }
            break;
          }
        }

        if (detected == null && !StringUtil.isEmpty(text)) {
          FileTypeManagerImpl.FileTypeWithDescriptor ftd = myFileTypeManager.patternsTable.findAssociatedFileTypeByHashBang(text);
          detected = ftd == null ? null : ftd.fileType();
        }
        if (detected == null) {
          detected = StringUtil.isEmpty(text) ? (bytes.getLength() == 0 ? DetectedByContentFileType.INSTANCE : UnknownFileType.INSTANCE): PlainTextFileType.INSTANCE;
          if (toLog()) {
            log("F: detectFromContentAndCache.processFirstBytes(" + file.getName() + "): " +
                "no detector was able to detect. assigned " + detected.getName());
          }
        }
        return detected;
      });

    if (toLog()) {
      try (InputStream newStream = ((FileSystemInterface)file.getFileSystem()).getInputStream(file)) {
        byte[] buffer2 = new byte[50];
        int n2 = newStream.read(buffer2, 0, buffer2.length);
        log("F: detectFromContentAndCache(" + file.getName() + "): result: " + fileType.getName() +
            "; newStream: " + streamInfo(newStream) +
            "; read: " + n2 +
            "; buffer: " + Arrays.toString(buffer2));
      }
    }

    if (LOG.isTraceEnabled()) {
      LOG.trace(file + "; type=" + fileType.getDescription() + "; " + counterAutoDetect);
    }

    // do not treat DetectedByContentFileType as a simple PlainTextFileType to give it a chance to re-detect itself later
    return preferDetectedByContent(fileType, fileTypeByName);
  }

  private record VirtualFileWithLength(@NotNull VirtualFile virtualFile, int length) {
  }

  private final DiskQueryRelay<VirtualFileWithLength, ByteArraySequence> myReadFirstBytesFromFileRelay = new DiskQueryRelay<>(pair -> {
    try {
      return readFirstBytesFromFile(pair.virtualFile(), pair.length());
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  });

  private @NotNull ByteArraySequence readFirstBytesFromFile(@NotNull VirtualFile file, int bufferLength) throws IOException {
    try (InputStream inputStream = ((FileSystemInterface)file.getFileSystem()).getInputStream(file)) {
      if (LOG_ACCESSED_FILES || toLog()) {
        log("F: detectFromContentAndCache(" + file.getName() + "):" + " inputStream=" + streamInfo(inputStream));
      }
      int fileLength = (int)Math.min(file.getLength(), bufferLength);
      byte[] content = ArrayUtil.newByteArray(fileLength);
      int n = readSafely(inputStream, content, content.length);
      return n > 0 ? new ByteArraySequence(content, 0, n) : ByteArraySequence.EMPTY;
    }
  }

  private @NotNull ByteArraySequence getFirstBytes(@NotNull VirtualFile file, byte @Nullable [] content) throws IOException {
    int bufferLength = getDetectFileBufferSize(file);
    if (content == null) {
      if (bufferLength == 0) {
        return ByteArraySequence.EMPTY;
      }
      try {
        return ProgressManager.getInstance().isInNonCancelableSection() || ApplicationManager.getApplication().isWriteIntentLockAcquired()
               ? readFirstBytesFromFile(file, bufferLength)
               : myReadFirstBytesFromFileRelay.accessDiskWithCheckCanceled(new VirtualFileWithLength(file, bufferLength));
      }
      catch (Exception e) {
        return ByteArraySequence.EMPTY;
      }
    }
    else {
      return content.length != 0 ? new ByteArraySequence(content, 0, Math.min(content.length, bufferLength)) : ByteArraySequence.EMPTY;
    }
  }

  private int getDetectFileBufferSize(@NotNull VirtualFile file) {
    if (!file.isCharsetSet()) {
      // when detecting type from content of a file with unknown charset we have to determine charset first,
      // which in turn may require file content. But in this case, the whole file content because the UTF surrogates may very well be at the end of the file.
      return FileUtilRt.getUserContentLoadLimit();
    }
    int bufferLength = cachedDetectFileBufferSize;
    if (bufferLength == -1) {
      List<FileTypeRegistry.FileTypeDetector> detectors = FileTypeRegistry.FileTypeDetector.EP_NAME.getExtensionList();
      //noinspection ForLoopReplaceableByForEach
      for (int i = 0; i < detectors.size(); i++) {
        FileTypeRegistry.FileTypeDetector detector = detectors.get(i);
        bufferLength = Math.max(bufferLength, detector.getDesiredContentPrefixLength());
      }
      if (bufferLength < 0) {
        bufferLength = FileUtilRt.getUserContentLoadLimit();
      }
      cachedDetectFileBufferSize = bufferLength;
    }
    return bufferLength;
  }

  private static @NotNull String readableFlags(long flags) {
    String result = "";
    if (BitUtil.isSet(flags, ATTRIBUTES_WERE_LOADED_MASK)) result += "ATTRIBUTES_WERE_LOADED_MASK";
    if (BitUtil.isSet(flags, AUTO_DETECT_WAS_RUN_MASK)) result += (result.isEmpty() ? "" :" | ") + "AUTO_DETECT_WAS_RUN_MASK";
    if (BitUtil.isSet(flags, AUTO_DETECTED_AS_BINARY_MASK)) result += (result.isEmpty() ? "" :" | ") + "AUTO_DETECTED_AS_BINARY_MASK";
    if (BitUtil.isSet(flags, AUTO_DETECTED_AS_TEXT_MASK)) result += (result.isEmpty() ? "" :" | ") + "AUTO_DETECTED_AS_TEXT_MASK";
    return result;
  }

  //null means the file was not auto-detected as text/binary
  private static @Nullable FileType textOrBinaryFromCachedFlags(long flags) {
    return BitUtil.isSet(flags, AUTO_DETECTED_AS_TEXT_MASK) ? PlainTextFileType.INSTANCE :
           BitUtil.isSet(flags, AUTO_DETECTED_AS_BINARY_MASK) ? UnknownFileType.INSTANCE :
           null;
  }

  @VisibleForTesting
  public void reparseLater(@NotNull List<? extends VirtualFile> changed) {
    if (Registry.is("filetype.reparse.with.coroutines")) {
      ReparseUtilKt.reparseLaterWithCoroutines(scope, changed);
    }
    else {
      ApplicationManager.getApplication()
        .invokeLater(() -> FileContentUtilCore.reparseFiles(changed), ApplicationManager.getApplication().getDisposed());
    }
  }

  // for diagnostics
  @SuppressWarnings("ConstantConditions")
  private static Object streamInfo(@NotNull InputStream stream) throws IOException {
    if (stream instanceof BufferedInputStream) {
      InputStream in = ReflectionUtil.getField(stream.getClass(), stream, InputStream.class, "in");
      byte[] buf = ReflectionUtil.getField(stream.getClass(), stream, byte[].class, "buf");
      int count = ReflectionUtil.getField(stream.getClass(), stream, int.class, "count");
      int pos = ReflectionUtil.getField(stream.getClass(), stream, int.class, "pos");
      String buffer = buf == null ? null : Arrays.toString(Arrays.copyOf(buf, Math.min(count, OUR_MAX_FILE_SIZE_TO_LOG)));
      return "BufferedInputStream(buf=" + buffer + ", count=" + count + ", pos=" + pos + ", in=" + streamInfo(in) + ")";
    }
    if (stream instanceof FileInputStream) {
      String path = ReflectionUtil.getField(stream.getClass(), stream, String.class, "path");
      FileChannel channel = ReflectionUtil.getField(stream.getClass(), stream, FileChannel.class, "channel");
      boolean closed = ReflectionUtil.getField(stream.getClass(), stream, boolean.class, "closed");
      int available = stream.available();
      File file = new File(path);
      Long channelSize = channel == null ? null : channel.size();
      String fileContent = loadFile(file, OUR_MAX_FILE_SIZE_TO_LOG);
      return "FileInputStream(path=" + path + ", available=" + available + ", closed=" + closed +
             ", channel=" + channel + ", channel.size=" + channelSize +
             ", file.exists=" + file.exists() + ", file.content='" + fileContent + "')";
    }
    return stream;
  }

  private static @NotNull String loadFile(@NotNull File file, int maxLength) throws IOException {
    try (Reader reader = new InputStreamReader(new FileInputStream(file), Charset.defaultCharset())) {
      int length = (int)Math.min(file.length(), maxLength);
      char[] result = FileUtil.loadText(reader, length);
      if (file.length() > maxLength) {
        return new String(result) + "\n\n+" + (file.length() - maxLength) + " bytes more";
      }
      else {
        return new String(result);
      }
    }
  }

  @TestOnly
  public void drainReDetectQueue() {
    reDetectExecutor.waitAllTasksExecuted(1, TimeUnit.MINUTES);
  }

  @TestOnly
  @NotNull Collection<VirtualFile> dumpReDetectQueue() {
    synchronized (filesToRedetect) {
      return new ArrayList<>(filesToRedetect);
    }
  }

  @TestOnly
  void reDetectAsync(boolean enable) {
    RE_DETECT_ASYNC = enable;
  }
}
