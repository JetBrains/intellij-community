// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.newvfs.persistent;

import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.newvfs.FileAttribute;
import com.intellij.openapi.vfs.newvfs.persistent.PersistentFSRecordsStorageFactory.OverMMappedFile;
import com.intellij.openapi.vfs.newvfs.persistent.recovery.VFSInitializationResult;
import com.intellij.openapi.vfs.newvfs.persistent.recovery.VFSRecoverer;
import com.intellij.platform.util.io.storages.StorageTestingUtils;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static com.intellij.openapi.vfs.newvfs.persistent.VFSInitException.ErrorCategory.DEFRAGMENTATION_REQUESTED;
import static com.intellij.openapi.vfs.newvfs.persistent.VFSInitException.ErrorCategory.IMPL_VERSION_MISMATCH;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Test VFS version management, rebuild on implementation version change, and other initialization aspects
 */
public class VFSInitializationTest {

  public static final FileAttribute TEST_FILE_ATTRIBUTE = new FileAttribute("VFSInitializationTest.TEST_ATTRIBUTE");
  @TempDir
  public Path temporaryDirectory;

  @Test
  public void connection_ReopenedWithSameVersion_HasDataFromPreviousTurn() throws IOException {
    final Path cachesDir = Files.createTempDirectory(temporaryDirectory, "");
    final int version = 1;

    final int recordsCountBeforeClose;
    final PersistentFSConnection connection = tryInit(cachesDir, version, PersistentFSConnector.RECOVERERS);
    try {
      final PersistentFSRecordsStorage records = connection.records();
      assertEquals(
        version,
        records.getVersion(),
        "connection.records.version == tryInit(version)"
      );
      //create few dummy records -- so we could check them exist after reopen:
      createRecords(connection, 3);
      recordsCountBeforeClose = records.recordsCount();
    }
    finally {
      connection.close();
    }

    final PersistentFSConnection reopenedConnection = tryInit(cachesDir, version, PersistentFSConnector.RECOVERERS);
    try {
      assertEquals(
        reopenedConnection.records().recordsCount(),
        recordsCountBeforeClose,
        "VFS should not be rebuild -- it should successfully load persisted version from disk"
      );
    }
    finally {
      reopenedConnection.close();
    }
  }


  @Test
  public void connection_ReopenedWithSameVersion_HasTimestampFromPreviousTurn() throws Exception {
    final Path cachesDir = Files.createTempDirectory(temporaryDirectory, "");
    final int version = 1;

    final long fsRecordsCreationTimestampBeforeDisconnect;
    final PersistentFSConnection connection = tryInit(cachesDir, version, PersistentFSConnector.RECOVERERS);
    try {
      final PersistentFSRecordsStorage records = connection.records();
      assertEquals(
        version,
        records.getVersion(),
        "connection.records.version == tryInit(version)"
      );
      //create few dummy records
      createRecords(connection, 3);

      fsRecordsCreationTimestampBeforeDisconnect = records.getTimestamp();
    }
    finally {
      disconnect(connection);
    }

    Thread.sleep(1000);

    final PersistentFSConnection reopenedConnection = tryInit(cachesDir, version, PersistentFSConnector.RECOVERERS);
    try {
      assertEquals(
        reopenedConnection.records().getTimestamp(),
        fsRecordsCreationTimestampBeforeDisconnect,
        "VFS should NOT be rebuild -- reopened VFS should have creation timestamp of VFS before disconnect"
      );
    }
    finally {
      disconnect(reopenedConnection);
    }
  }

  @Test
  public void connection_ReopenedWithDifferentVersion_Fails() throws Exception {
    final Path cachesDir = Files.createTempDirectory(temporaryDirectory, "");
    final int version = 1;
    final PersistentFSConnection connection = tryInit(cachesDir, version, PersistentFSConnector.RECOVERERS);
    assertEquals(
      version,
      connection.records().getVersion(),
      "connection.records.version == tryInit(version)"
    );
    disconnect(connection);


    final int differentVersion = version + 1;
    try {
      PersistentFSConnection reConnection = tryInit(cachesDir, differentVersion, PersistentFSConnector.RECOVERERS);
      disconnect(reConnection);
      fail(
        "VFS opening must fail, since the supplied 'current' version is different from that was used to initialize on-disk structures before");
    }
    catch (VFSInitException e) {
      assertEquals(
        IMPL_VERSION_MISMATCH,
        e.category(),
        "rebuildCause must be IMPL_VERSION_MISMATCH"
      );
    }
  }

  @Test
  public void connection_corruptionMarkerFileIsCreatedOnAsk_AndContainCorruptionReasonAndCauseExceptionTrace() throws Exception {
    Path cachesDir = Files.createTempDirectory(temporaryDirectory, "");

    final String corruptionReason = "VFS corrupted because I said so";
    final String corruptionCauseMessage = "Something happens here";

    final VFSInitializationResult initializationResult = PersistentFSConnector.connect(
      cachesDir,
      /*version: */ 1
    );
    PersistentFSConnection connection = initializationResult.connection;
    final Path corruptionMarkerFile = connection.paths().getCorruptionMarkerFile();
    try {
      connection.scheduleVFSRebuild(
        corruptionReason,
        new Exception(corruptionCauseMessage)
      );
    }
    finally {
      disconnect(connection);
    }

    assertTrue(
      Files.exists(corruptionMarkerFile),
      "Corruption marker file " + corruptionMarkerFile + " must be created"
    );

    final String corruptingMarkerContent = Files.readString(corruptionMarkerFile, UTF_8);
    assertTrue(
      corruptingMarkerContent.contains(corruptionReason),
      "Corruption file must contain corruption reason [" + corruptionReason + "]: " + corruptingMarkerContent
    );
    assertTrue(
      corruptingMarkerContent.contains(corruptionCauseMessage),
      "Corruption file must contain corruption cause [" + corruptionCauseMessage + "]: " + corruptingMarkerContent
    );
  }

  //================ corruptions: ============================================================

  /**
   * This is a test without a recovery (recoverers=[])
   *
   * @see VFSCorruptionRecoveryTest for various recovery scenarios
   */
  @Test
  public void VFS_init_WithoutRecoverers_Fails_If_AnyStorageFileRemoved() throws Exception {
    //We want to verify that initialization quick-checks are able to detect corruptions.
    // The verification is very rough: just remove one of the data files and see if VFS
    // init fails. Missed data file is nowhere a typical corruption, but it helps at
    // least verify the main quick-check logic.
    // Ideally, we should introduce random corruptions to data files, and see if VFS init
    // is able to detect _that_ -- but this is a much larger task, especially since we know
    // quick-checks are really not 100% sensitive -- they could miss some corruptions.
    // So full-scale sampling of quick-checks sensitivity to various kinds of corruptions
    // -- is a dedicated task, while here we do something that fits in a unit-test:


    //skip IN_MEMORY impl, since it is not really persistent
    List<PersistentFSRecordsStorageFactory> allStorageKinds = List.of(new OverMMappedFile());

    List<String> filesNotLeadingToVFSRebuild = new ArrayList<>();
    for (PersistentFSRecordsStorageFactory storageKind : allStorageKinds) {
      int vfsFilesCount = 1;
      int vfsVersion;
      for (int i = 0; i < vfsFilesCount; i++) {
        Path cachesDir = Files.createTempDirectory(temporaryDirectory, "");
        PersistentFSRecordsStorageFactory.setStorageImplementation(storageKind);


        try (FSRecordsImpl fsRecords = FSRecordsImpl.connect(cachesDir)) {
          //add something to VFS so it is not empty
          int testFileId = fsRecords.createRecord();
          fsRecords.setName(testFileId, "test");
          try (var stream = fsRecords.writeContent(testFileId, false)) {
            stream.writeUTF("test");
          }
          try (var stream = fsRecords.writeAttribute(testFileId, TEST_FILE_ATTRIBUTE)) {
            stream.writeInt(42);
          }
          vfsVersion = fsRecords.getVersion();
        }

        Path[] vfsFilesToTryDeleting = Files.list(cachesDir)
          .filter(path -> Files.isRegularFile(path))
          //ResizableMappedFile recovers .len file, so don't waste time deleting it:
          .filter(path -> !path.getFileName().toString().endsWith(".len"))
          //DurableEnumerator recovers hashToId mapping from valuesLog content:
          .filter(path -> !path.getFileName().toString().endsWith(".hashToId"))
          .sorted()
          .toArray(Path[]::new);
        vfsFilesCount = vfsFilesToTryDeleting.length;
        Path fileToDelete = vfsFilesToTryDeleting[i];

        FileUtil.delete(fileToDelete);

        //reopen:
        PersistentFSRecordsStorageFactory.setStorageImplementation(storageKind);
        try {
          PersistentFSConnection connection = tryInit(cachesDir, vfsVersion, Collections.emptyList());
          try {
            filesNotLeadingToVFSRebuild.add(fileToDelete.getFileName().toString());
          }
          finally {
            connection.close();
          }
        }
        catch (IOException ex) {
          if (ex instanceof VFSInitException vfsLoadEx) {
            System.out.println(fileToDelete.getFileName().toString() + " removed -> " + vfsLoadEx.category());
          }
        }
      }

      assertTrue(
        filesNotLeadingToVFSRebuild.isEmpty(),
        "VFS[" + storageKind + "] is not rebuilt if one of " + filesNotLeadingToVFSRebuild + " is deleted"
      );
    }
  }


  //================ more top-level tests ============================================================

  @Test
  public void VFS_isRebuilt_OnlyIf_ImplementationVersionChanged() throws Exception {
    //skip IN_MEMORY impl, since it is not really persistent
    final List<PersistentFSRecordsStorageFactory> allKinds = List.of(new OverMMappedFile());

    //check all combinations (from->to) of implementations:
    for (PersistentFSRecordsStorageFactory kindBefore : allKinds) {
      for (PersistentFSRecordsStorageFactory kindAfter : allKinds) {
        Path cachesDir = Files.createTempDirectory(temporaryDirectory, "");
        PersistentFSRecordsStorageFactory.setStorageImplementation(kindBefore);
        long firstVfsCreationTimestamp;
        try(FSRecordsImpl vfs = FSRecordsImpl.connect(cachesDir)) {
          firstVfsCreationTimestamp = vfs.getCreationTimestamp();
        }
        Thread.sleep(500);//ensure system clock is moving

        //reopen:
        PersistentFSRecordsStorageFactory.setStorageImplementation(kindAfter);

        try (FSRecordsImpl reopenedVfs = FSRecordsImpl.connect(cachesDir)) {
          long reopenedVfsCreationTimestamp = reopenedVfs.getCreationTimestamp();

          if (kindBefore == kindAfter) {
            assertEquals(
              firstVfsCreationTimestamp,
              reopenedVfsCreationTimestamp,
              "VFS must NOT be rebuild since storage version impl is not changed (" + kindBefore + " -> " + kindAfter + ")"
            );
          }
          else {
            assertNotEquals(
              firstVfsCreationTimestamp,
              reopenedVfsCreationTimestamp,
              "VFS MUST be rebuild from scratch since storage version impl is changed (" + kindBefore + " -> " + kindAfter + ")"
            );
          }
        }
      }
    }
  }

  @Test
  public void VFS_MustNOT_FailOnReopen_if_ExplicitlyDisconnected() throws IOException {
    final Path cachesDir = Files.createTempDirectory(temporaryDirectory, "");
    final int version = 1;

    final PersistentFSConnection connection = tryInit(cachesDir, version, PersistentFSConnector.RECOVERERS);
    //stamps connectionStatus=SAFELY_CLOSED_MAGIC
    connection.close();

    final PersistentFSConnection reopenedConnection = tryInit(cachesDir, version, PersistentFSConnector.RECOVERERS);
    try {
      assertTrue(reopenedConnection.records().wasClosedProperly(),
                 "records must report 'closedProperly' since connection was properly disconnect()-ed");
      assertTrue(reopenedConnection.records().wasAlwaysClosedProperly(),
                 "records must report 'alwaysClosedProperly' since connection was properly disconnect()-ed");
    }
    finally {
      reopenedConnection.close();
    }
  }

  @Test
  public void VFS_Must_FailOnReopen_RequestingRebuild_if_NOT_ExplicitlyDisconnected() throws IOException {
    final Path cachesDir = Files.createTempDirectory(temporaryDirectory, "");
    final int version = 1;

    final PersistentFSConnection connection = tryInit(cachesDir, version, PersistentFSConnector.RECOVERERS);
    connection.force(); //persist VFS initial state
    try {
      final PersistentFSRecordsStorage records = connection.records();
      records.force();

      //do NOT call connection.close() -- just reopen the connection:

      try {
        PersistentFSConnection conn = tryInit(cachesDir, version, PersistentFSConnector.RECOVERERS);
        try {
          fail("VFS init must fail (with error ~ NOT_CLOSED_SAFELY)");
        }
        finally {
          conn.close();
        }
      }
      catch (VFSInitException requestToRebuild) {
        //FIXME RC: this is a testing problem, not a code problem: with current API there is no way to emulate
        //  'incorrect shutdown' without opening a second PersistentFSConnection before closing the first one.
        //  This path can fail earlier than connectionStatus check, so the category check is disabled for now.
        //OK, this is what we expect:
        //assertEquals(
        //  "rebuildCause must be NOT_CLOSED_PROPERLY",
        //  NOT_CLOSED_PROPERLY,
        //  requestToRebuild.category()
        //);
      }
    }
    finally {
      connection.close();
    }
  }

  @Test
  public void VFS_Must_FailOnReopen_RequestingRebuild_if_DefragmentationRequested() throws IOException {
    Path cachesDir = Files.createTempDirectory(temporaryDirectory, "");
    int version = 1;

    PersistentFSConnection connection = tryInit(cachesDir, version, PersistentFSConnector.RECOVERERS);
    try {
      connection.scheduleDefragmentation();
    }
    finally {
      connection.close();
    }

    try {
      try {
        PersistentFSConnection conn = tryInit(cachesDir, version, PersistentFSConnector.RECOVERERS);
        try {
          fail("VFS init must fail (with error ~ DEFRAGMENTATION_REQUESTED)");
        }
        finally {
          conn.close();
        }
      }
      catch (VFSInitException requestToDefragmentation) {
        //OK, this is what we expect:
        assertEquals(
          DEFRAGMENTATION_REQUESTED,
          requestToDefragmentation.category(),
          "rebuildCategory must be DEFRAGMENTATION_REQUESTED"
        );
      }
    }
    finally {
      connection.close();
    }
  }

  //================ infrastructure: ================================================================


  private final List<PersistentFSConnection> connectionsOpened = new ArrayList<>();

  private @NotNull PersistentFSConnection tryInit(Path cachesDir,
                                                  int version,
                                                  List<VFSRecoverer> recoverers) throws IOException {
    PersistentFSConnection connection = PersistentFSConnector.tryInit(
      cachesDir,
      version,
      recoverers
    );
    connectionsOpened.add(connection);
    return connection;
  }

  private static void disconnect(PersistentFSConnection connection) throws Exception {
    connection.close();
  }

  @AfterEach
  public void tearDown() throws Exception {
    PersistentFSRecordsStorageFactory.resetStorageImplementation();

    for (PersistentFSConnection connection : connectionsOpened) {
      connection.close();
    }
    for (PersistentFSConnection connection : connectionsOpened) {
      StorageTestingUtils.bestEffortToCloseAndClean(connection);
    }
  }

  private static void createRecords(final PersistentFSConnection connection,
                                    final int nRecords) throws IOException {
    final PersistentFSRecordsStorage records = connection.records();
    for (int i = 0; i < nRecords; i++) {
      records.allocateRecord();
    }
  }
}
