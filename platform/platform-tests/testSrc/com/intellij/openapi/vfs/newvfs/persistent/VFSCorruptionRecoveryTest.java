// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.newvfs.persistent;

import com.intellij.ide.plugins.CurrentProductMode;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.newvfs.FileAttribute;
import com.intellij.openapi.vfs.newvfs.persistent.recovery.ContentStoragesRecoverer;
import com.intellij.openapi.vfs.newvfs.persistent.recovery.NotClosedProperlyRecoverer;
import com.intellij.openapi.vfs.newvfs.persistent.recovery.VFSInitializationResult;
import com.intellij.platform.productMode.ProductMode;
import com.intellij.platform.util.io.storages.StorageTestingUtils;
import com.intellij.platform.util.io.storages.blobstorage.StreamlinedBlobStorageOverMMappedFile;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Tests VFS's ability to recover from various corruptions
 */
public class VFSCorruptionRecoveryTest {

  public static final FileAttribute TEST_FILE_ATTRIBUTE = new FileAttribute("VFSCorruptionRecoveryTest.TEST_ATTRIBUTE");

  @TempDir
  public Path temporaryDirectory;

  /**
   * All the data files VFS contains, which is worth to mess up for testing corruptions
   * (i.e. some files could be excluded if they aren't worth the efforts)
   */
  private List<String> vfsCrucialDataFilesNames;

  @BeforeEach
  public void setup() throws Exception {
    Path cachesDir = Files.createTempDirectory(temporaryDirectory, "");

    setupVFSFillSomeDataAndClose(cachesDir);
    vfsCrucialDataFilesNames = Files.list(cachesDir)
      .filter(path -> Files.isRegularFile(path))
      //ResizableMappedFile _is_ able to recover .len file, so don't waste time deleting it
      .filter(path -> !path.getFileName().toString().endsWith(".len"))
      //DurableEnumerator recovers hashToId mapping from valuesLog content:
      .filter(path -> !path.getFileName().toString().endsWith(".hashToId"))
      .sorted()
      .map(path -> path.getFileName().toString())
      .toList();
  }

  //================ Generic corruptions/inconsistency detection:

  @Test
  public void VFS_init_WithDefaultRecoverers_Fails_If_FileHeaderCorrupted() throws Exception {
    //We want to verify that initialization quick-checks are able to detect corruptions.
    // The verification is very rough: we modify random byte from the first 8 bytes of data
    // file and see if
    // 1) VFS initializes OK 2) but only on 2nd attempt -- i.e. first attempt must fail
    //
    // Single corrupted byte is not very generic 'corruption model', but it helps to verify
    // the simplest file-type checks most storages do on open.
    // And the whole scenario is actually quite similar to a real scenario there we open IDE
    // with storage type/format changed -- so even being not general enough, the test +/-
    // directly models (checks) at least one useful real-life scenario.
    //
    // Ideally, we should introduce random corruptions _everywhere_ in data files, and see if
    // VFS init is able to detect _that_ -- but this is a much larger task. And also we don't
    // _aim_ to detect all types of corruptions -- VFS does not use CRC/ECC for consistency
    // checks, and we don't plan to. I.e. we know we won't be able to detect all random corruptions,
    // so such test will fail anyway.


    List<String> vfsFilesToTryCorrupt = vfsCrucialDataFilesNames.stream()
      //old-school ContentStorage doesn't recognize corruptions:
      .filter(name -> !name.startsWith("content.dat"))
      //attributes_enum is plain text, has no way to recognize corruptions:
      .filter(name -> !name.startsWith("attributes_enums.dat"))
      //fs-records has no magicWord, and hence not always recognize corruption in first 8 bytes:
      .filter(name -> !name.startsWith("records.dat"))
      .toList();

    //contentHashes recovered by VFSContentStorage internally, without involving VFS Recoverers,
    // hence this recovery is not reported in .recoverInfo()
    List<String> vfsFilesSilentlyRecovering = vfsCrucialDataFilesNames.stream()
      .filter(name -> name.startsWith("contentHashes.dat"))
      .toList();

    List<String> filesCorruptionsVFSCantOvercome = new ArrayList<>();
    List<String> filesCorruptionsVFSCantDetect = new ArrayList<>();
    int vfsFilesCount = vfsFilesToTryCorrupt.size();
    for (int i = 0; i < vfsFilesCount; i++) {
      String dataFileNameToCorrupt = vfsFilesToTryCorrupt.get(i);

      Path cachesDir = Files.createTempDirectory(temporaryDirectory, "");

      setupVFSFillSomeDataAndClose(cachesDir);

      Path fileToCorrupt = Files.list(cachesDir)
        .filter(path -> Files.isRegularFile(path))
        .filter(path -> path.getFileName().toString().equals(dataFileNameToCorrupt))
        .findFirst().orElse(null);
      if (fileToCorrupt == null) {
        fail("Can't corrupt[" + dataFileNameToCorrupt + "] -- there is no such file amongst \n" + Files.list(cachesDir).toList());
      }

      corruptFileHeader(fileToCorrupt);

      try {
        //try reopen:
        FSRecordsImpl vfs = FSRecordsImpl.connect(cachesDir);
        boolean noRecovery = vfs.connection().recoveryInfo().recoveredErrors.isEmpty();
        boolean notCreatedAnew = !vfs.initializationResult().vfsCreatedAnew;
        boolean noFailedAttempts = vfs.initializationResult().attemptsFailures.isEmpty();
        if (noFailedAttempts && noRecovery && notCreatedAnew) {
          System.out.println(fileToCorrupt.getFileName() + " corrupted, but VFS init-ed as-if not");
          filesCorruptionsVFSCantDetect.add(fileToCorrupt.getFileName().toString());
        }
        vfs.close();
      }
      catch (Throwable t) {
        System.out.println(fileToCorrupt.getFileName() + " corrupted -> " + t);
        t.printStackTrace();
        filesCorruptionsVFSCantOvercome.add(fileToCorrupt.getFileName().toString());
      }
    }

    assertTrue(
      filesCorruptionsVFSCantOvercome.isEmpty(),
      "VFS init must NOT fail if any of " + filesCorruptionsVFSCantOvercome + " is corrupted"
    );

    filesCorruptionsVFSCantDetect.removeAll(vfsFilesSilentlyRecovering);
    assertTrue(
      filesCorruptionsVFSCantDetect.isEmpty(),
      "VFS must DETECT corruptions in any of " + filesCorruptionsVFSCantDetect + " files (and recover, and report recovery)"
    );
  }

  @Test
  public void VFS_init_WithoutRecoverers_Fails_If_AnyStorageFileRemoved() throws Exception {
    //We want to verify that initialization quick-checks are able to detect corruptions.
    // The verification is very rough: just remove one of the data files and see if VFS
    // init fails. Missed data file is by no means a typical corruption, but it helps at
    // least verify the main quick-check logic.
    // Ideally, we should introduce random corruptions to data files, and see if VFS init
    // is able to detect _that_ -- but this is a much larger task, especially since we know
    // quick-checks are really not 100% sensitive -- they could miss some corruptions.
    // So full-scale sampling of quick-checks sensitivity to various kinds of corruptions
    // -- is a dedicated task, while here we do something that fits in a unit-test:


    List<String> filesNotLeadingToVFSRebuild = new ArrayList<>();
    int vfsFilesCount = vfsCrucialDataFilesNames.size();
    for (int i = 0; i < vfsFilesCount; i++) {
      String dataFileNameToDelete = vfsCrucialDataFilesNames.get(i);

      Path cachesDir = Files.createTempDirectory(temporaryDirectory, "");

      setupVFSFillSomeDataAndClose(cachesDir);

      Path fileToDelete = Files.list(cachesDir)
        .filter(path -> Files.isRegularFile(path))
        .filter(path -> path.getFileName().toString().equals(dataFileNameToDelete))
        .findFirst().orElse(null);
      if (fileToDelete == null) {
        fail("Can't delete[" + dataFileNameToDelete + "] -- there is no such file amongst \n" + Files.list(cachesDir).toList());
      }

      FileUtil.delete(fileToDelete);

      try {
        //try reopen:
        PersistentFSConnector.tryInit(
          cachesDir,
          FSRecordsImpl.currentImplementationVersion(),
          Collections.emptyList()
        );
        filesNotLeadingToVFSRebuild.add(fileToDelete.getFileName().toString());
      }
      catch (IOException ex) {
        if (ex instanceof VFSInitException vfsLoadEx) {
          System.out.println(fileToDelete.getFileName().toString() + " removed -> " + vfsLoadEx.category());
        }
      }
    }

    assertTrue(
      filesNotLeadingToVFSRebuild.isEmpty(),
      "VFS must be rebuilt when each of it's crucial files is deleted" +
      " -- but deleting of " + filesNotLeadingToVFSRebuild + " didn't lead to rebuild"
    );
  }


  //================ Attributes corruption:

  @Test
  public void VFS_init_WithDefaultRecoverers_Fails_If_AttributeStorageRecordHeaderCorrupted() throws Exception {

    List<String> filesCorruptionsVFSCantOvercome = new ArrayList<>();
    List<String> filesCorruptionsVFSCantDetect = new ArrayList<>();

    Path cachesDir = Files.createTempDirectory(temporaryDirectory, "");

    setupVFSFillSomeDataAndClose(cachesDir);

    Path fileToCorrupt = Files.list(cachesDir)
      .filter(path -> Files.isRegularFile(path))
      .filter(path -> path.getFileName().toString().equals("attributes.dat"))
      .findFirst().orElse(null);
    if (fileToCorrupt == null) {
      fail("Can't corrupt[attributes.dat] -- there is no such file amongst \n" + Files.list(cachesDir).toList());
    }

    corruptAttributeRecord(fileToCorrupt);

    try {
      //try reopen:
      FSRecordsImpl vfs = FSRecordsImpl.connect(cachesDir);
      boolean noRecovery = vfs.connection().recoveryInfo().recoveredErrors.isEmpty();
      boolean notCreatedAnew = !vfs.initializationResult().vfsCreatedAnew;
      boolean noFailedAttempts = vfs.initializationResult().attemptsFailures.isEmpty();
      if (noFailedAttempts && noRecovery && notCreatedAnew) {
        System.out.println(fileToCorrupt.getFileName() + " corrupted, but VFS init-ed as-if not");
        filesCorruptionsVFSCantDetect.add(fileToCorrupt.getFileName().toString());
      }
      vfs.close();
    }
    catch (Throwable t) {
      System.out.println(fileToCorrupt.getFileName() + " corrupted -> " + t);
      t.printStackTrace();
      filesCorruptionsVFSCantOvercome.add(fileToCorrupt.getFileName().toString());
    }

    assertTrue(
      filesCorruptionsVFSCantOvercome.isEmpty(),
      "VFS init must NOT fail if any of " + filesCorruptionsVFSCantOvercome + " is corrupted"
    );

    assertTrue(
      filesCorruptionsVFSCantDetect.isEmpty(),
      "VFS must detect if any of " + filesCorruptionsVFSCantDetect + " is corrupted"
    );
  }

  private void corruptAttributeRecord(@NotNull Path attributeStoragePath) throws IOException {
    ByteBuffer buffer = ByteBuffer.allocate(8);
    try (SeekableByteChannel channel = Files.newByteChannel(attributeStoragePath, WRITE, READ)) {
      channel.position(StreamlinedBlobStorageOverMMappedFile.HeaderLayout.HEADER_SIZE);
      channel.read(buffer);
      buffer.putInt(0, buffer.getInt(0) + 1);//field: fileId (backref)

      buffer.rewind();

      channel.position(StreamlinedBlobStorageOverMMappedFile.HeaderLayout.HEADER_SIZE);
      channel.write(buffer);
    }
    //TODO RC: corrupt attribute record _header_ and check VFS able to detect and recover it
    //PersistentFSLoader.
    //new StreamlinedBlobStorageOverMMappedFile()
  }


  //================ NOT_CLOSED_PROPERLY:

  @Test
  public void VFS_init_WithoutRecoverers_Fails_If_NotClosedProperly() throws Exception {
    Path cachesDir = Files.createTempDirectory(temporaryDirectory, "");

    setupVFSFillSomeDataAndClose(cachesDir);
    emulateImproperClose(cachesDir);

    try {
      //try reopen:
      PersistentFSConnection connection = PersistentFSConnector.tryInit(
        cachesDir,
        FSRecordsImpl.currentImplementationVersion(),
        Collections.emptyList()
      );
      connection.close();
      fail("VFS wasn't closed properly, no recoverers -> VFS init must fail");
    }
    catch (VFSInitException ex) {
      assertEquals(
        VFSInitException.ErrorCategory.NOT_CLOSED_PROPERLY,
        ex.category(),
        "VFS wasn't closed properly, no recoverers -> VFS init must fail with NOT_CLOSED_PROPERLY"
      );
    }
  }

  @Test
  public void VFS_init_WithNotCloseRecoverer_Succeed_If_NotClosedProperly_AndNoOtherSignsOfErrors() throws Exception {
    Path cachesDir = Files.createTempDirectory(temporaryDirectory, "");

    setupVFSFillSomeDataAndClose(cachesDir);
    emulateImproperClose(cachesDir);

    //try reopen with NotClosedProperlyRecoverer():
    PersistentFSConnection connection = PersistentFSConnector.tryInit(
      cachesDir,
      FSRecordsImpl.currentImplementationVersion(),
      Collections.singletonList(new NotClosedProperlyRecoverer())
    );
    connection.close();
  }

  @Test
  public void VFS_connect_InLightMonolith_RebuildsVFS_If_NotClosedProperly() throws Exception {
    Path cachesDir = Files.createTempDirectory(temporaryDirectory, "");

    setupVFSFillSomeDataAndClose(cachesDir);
    emulateImproperClose(cachesDir);

    VFSInitializationResult result = CurrentProductMode.INSTANCE.withProductMode(
      ProductMode.LIGHT_MONOLITH,
      () -> PersistentFSConnector.connect(cachesDir, FSRecordsImpl.currentImplementationVersion())
    );
    try {
      assertEquals(
        1,
        result.attemptsFailures.size(),
        "VFS wasn't closed properly in Light -> the first attempt must fail without a recovery"
      );
      assertTrue(
        result.vfsCreatedAnew,
        "VFS wasn't closed properly in Light -> VFS must be rebuilt from scratch"
      );
    }
    finally {
      result.connection.close();
    }
  }


  //================ Content/content hashes inconsistency detection:

  @Test
  public void VFS_init_WithContentStoragesRecoverer_DoesntFail_If_ContentHashesStorageFilesRemoved() throws Exception {
    List<String> contentHashesDataFilesNames = vfsCrucialDataFilesNames.stream().filter(name -> name.contains("contentHashes")).toList();
    for (int i = 0; i < contentHashesDataFilesNames.size(); i++) {
      String contentHashesDataFileNameToDelete = contentHashesDataFilesNames.get(i);

      Path cachesDir = Files.createTempDirectory(temporaryDirectory, "");
      setupVFSFillSomeDataAndClose(cachesDir);

      Path contentHashesFileToDelete = Files.list(cachesDir)
        .filter(path -> Files.isRegularFile(path))
        .filter(path -> path.getFileName().toString().equals(contentHashesDataFileNameToDelete))
        .findFirst().orElse(null);
      if (contentHashesFileToDelete == null) {
        fail(
          "Can't delete[" + contentHashesDataFileNameToDelete + "] -- there is no such file amongst \n" + Files.list(cachesDir).toList());
      }

      FileUtil.delete(contentHashesFileToDelete);

      //reopen:
      PersistentFSConnection connection = PersistentFSConnector.tryInit(
        cachesDir,
        FSRecordsImpl.currentImplementationVersion(),
        List.of(new ContentStoragesRecoverer())
      );
      connection.close();
    }
  }


  @Test
  public void VFS_init_WithContentStoragesRecoverer_DoesntFail_If_ContentStorageFilesRemoved() throws Exception {
    List<String> contentStorageDataFilesNames = vfsCrucialDataFilesNames.stream().filter(name -> name.contains("content.dat")).toList();
    for (int i = 0; i < contentStorageDataFilesNames.size(); i++) {
      String contentStorageDataFileNameToDelete = contentStorageDataFilesNames.get(i);

      Path cachesDir = Files.createTempDirectory(temporaryDirectory, "");
      setupVFSFillSomeDataAndClose(cachesDir);

      Path contentHashesFileToDelete = Files.list(cachesDir)
        .filter(path -> Files.isRegularFile(path))
        .filter(path -> path.getFileName().toString().equals(contentStorageDataFileNameToDelete))
        .findFirst().orElse(null);
      if (contentHashesFileToDelete == null) {
        fail(
          "Can't delete[" + contentStorageDataFileNameToDelete + "] -- there is no such file amongst \n" + Files.list(cachesDir).toList());
      }

      FileUtil.delete(contentHashesFileToDelete);

      //reopen:
      PersistentFSConnection connection = PersistentFSConnector.tryInit(
        cachesDir,
        FSRecordsImpl.currentImplementationVersion(),
        List.of(new ContentStoragesRecoverer())
      );
      try {
        assertTrue(
          connection.recoveryInfo().invalidateContentIds,
          "contentIds must be invalidated since ContentStorage was cleared"
        );
      }
      finally {
        connection.close();
      }
    }
  }


  //================ infrastructure: ================================================================

  private static void corruptFileHeader(@NotNull Path fileToCorrupt) throws IOException {
    ByteBuffer header = ByteBuffer.allocate(8).clear();
    ThreadLocalRandom rnd = ThreadLocalRandom.current();
    try (FileChannel channel = FileChannel.open(fileToCorrupt, READ, WRITE)) {
      int bytesRead = channel.read(header, 0);
      int byteIndexToCorrupt = rnd.nextInt(bytesRead);
      byte byteToCorrupt = header.get(byteIndexToCorrupt);
      header.put(byteIndexToCorrupt, (byte)(byteToCorrupt + 1));
      header.rewind();
      int bytesWritten = channel.write(header, 0);
      assert bytesWritten == bytesRead : bytesWritten + " <> " + bytesRead;
      System.out.println(
        "[" + fileToCorrupt.getFileName() + "]: header[" + byteIndexToCorrupt + "]{" + byteToCorrupt + " -> " + (byteToCorrupt + 1) + "}");
    }
  }


  private static void setupVFSFillSomeDataAndClose(Path cachesDir) throws Exception {
    try (FSRecordsImpl fsRecords = FSRecordsImpl.connect(cachesDir)){
      //add something to VFS so it is not empty
      int testFileId = fsRecords.createRecord();
      fsRecords.setName(testFileId, "test");
      try (var stream = fsRecords.writeContent(testFileId, false)) {
        stream.writeUTF("test");
      }
      try (var stream = fsRecords.writeAttribute(testFileId, TEST_FILE_ATTRIBUTE)) {
        stream.writeInt(42);
      }
    }
  }

  private static void emulateImproperClose(Path cachesDir) throws IOException {
    //RC: don't use StorageTestingUtils.emulateImproperClose(fsRecords) since JVM crash is quite
    //    likely: VFSFlusher still does its flushing even after memory buffers are unmapped, and
    //    .emulateImproperClose() doesn't stop the flusher, or not guaranteed to stop it early
    //    enough

    long ownerProcessIdOffset = PersistentFSRecordsOverMMappedFile.FileHeader.LAYOUT.byteOffset(
      PersistentFSRecordsOverMMappedFile.FileHeader.OWNER_PROCESS_ID_FIELD);

    int crashedProcessId = Integer.MAX_VALUE;//should be != current processId
    PersistentFSPaths paths = new PersistentFSPaths(cachesDir);
    Path recordsPath = paths.storagePath("records");
    try (SeekableByteChannel channel = Files.newByteChannel(recordsPath, WRITE)) {
      ByteBuffer oneFieldBuffer = ByteBuffer.allocate(Integer.BYTES)
        .order(ByteOrder.nativeOrder())
        .putInt(crashedProcessId)
        .clear();

      channel.position(ownerProcessIdOffset);
      channel.write(oneFieldBuffer);
    }
  }

  @AfterEach
  public void tearDown() throws Exception {
  }
}
