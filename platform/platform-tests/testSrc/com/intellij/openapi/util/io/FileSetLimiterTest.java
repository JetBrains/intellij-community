// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.util.io;

import org.assertj.core.api.Assertions;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class FileSetLimiterTest {

  public static final int MAX_FILES_TO_KEEP = 14;

  @TempDir
  Path temporaryDirectory;

  @Test
  public void createdFileNameHasDesiredFormat() throws IOException, ParseException {
    final Path dir = Files.createTempDirectory(temporaryDirectory, "");

    final String dateTimeFormat = "yyyy-MM-dd-HH-mm-ss";
    final String dateAsString = "2022-11-04-21-08-13";

    final Date parsedDateTime = new SimpleDateFormat(dateTimeFormat)
      .parse(dateAsString);
    final Clock clock = clockPositionedAt(parsedDateTime.getTime());

    final Path path = FileSetLimiter.inDirectory(dir)
      .withBaseNameAndDateFormatSuffix("my-file.log", dateTimeFormat)
      .withMaxFilesToKeep(MAX_FILES_TO_KEEP)
      .createNewFile(clock);

    assertEquals(path.getFileName().toString(),
                 "my-file." + dateAsString + ".log",
                 "Created file should have name [my-file." + dateAsString + ".log]"
    );
  }

  @Test
  public void limiterKeepsLimitTheTotalNumberOfExistingFiles() throws IOException {
    final Path dir = Files.createTempDirectory(temporaryDirectory, "");
    final long nowMs = System.currentTimeMillis();

    for (int filesCreated = 1; filesCreated <= 2 * MAX_FILES_TO_KEEP; filesCreated++) {
      final Clock clock = clockPositionedAt(nowMs + SECONDS.toMillis(filesCreated));

      FileSetLimiter.inDirectory(dir)
        .withBaseNameAndDateFormatSuffix("my-file.log", "yyyy-MM-dd-HH-mm-ss")
        .withMaxFilesToKeep(MAX_FILES_TO_KEEP)
        .createNewFile(clock);

      try (var files = Files.list(dir)) {
        final long filesCount = files.count();
        assertEquals(
          Math.min(filesCreated, MAX_FILES_TO_KEEP),
          filesCount,
          "No more than maxFilesToKeep(" + MAX_FILES_TO_KEEP + ") files are exist in any given moment"
        );
      }
    }
  }

  @Test
  public void limiterRemovesOldestFilesAndKeepNewestOnes() throws IOException {
    final Path dir = Files.createTempDirectory(temporaryDirectory, "");
    final long nowMs = System.currentTimeMillis();

    final List<Path> createdFiles = new ArrayList<>();
    for (int filesCreated = 1; filesCreated <= 4 * MAX_FILES_TO_KEEP; filesCreated++) {
      final Clock clock = clockPositionedAt(nowMs + SECONDS.toMillis(filesCreated));

      final Path newFile = FileSetLimiter.inDirectory(dir)
        .withBaseNameAndDateFormatSuffix("my-file.log", "yyyy-MM-dd-HH-mm-ss")
        .withMaxFilesToKeep(MAX_FILES_TO_KEEP)
        .createNewFile(clock);
      createdFiles.add(newFile);

      for (int i = 0; i < createdFiles.size(); i++) {
        final Path createdFile = createdFiles.get(i);
        final int indexCountingBackwards = createdFiles.size() - i;
        if (indexCountingBackwards <= MAX_FILES_TO_KEEP) {
          assertTrue(
            Files.exists(createdFile),
            "File " + createdFile + " is fresh enough (" + indexCountingBackwards + "-th), should still exist"
          );
        }
        else {
          assertFalse(
            Files.exists(createdFile),
            "File " + createdFile + " is old enough (" + indexCountingBackwards + "-th) should NOT exist"
          );
        }
      }
    }
  }


  @Test
  public void mostRecentFileIsIndeedMostRecent() throws IOException {
    final Path dir = Files.createTempDirectory(temporaryDirectory, "");
    final long nowMs = System.currentTimeMillis();

    final FileSetLimiter fileSetLimiter = FileSetLimiter.inDirectory(dir)
      .withBaseNameAndDateFormatSuffix("my-file.log", "yyyy-MM-dd-HH-mm-ss")
      .withMaxFilesToKeep(MAX_FILES_TO_KEEP);

    for (int filesCreated = 1; filesCreated <= 4 * MAX_FILES_TO_KEEP; filesCreated++) {
      final Clock clock = clockPositionedAt(nowMs + SECONDS.toMillis(filesCreated));
      final Path fileJustCreated = fileSetLimiter.createNewFile(clock);

      assertEquals(
        fileJustCreated,
        fileSetLimiter.mostRecentFile().get(),
        ".mostRecentFile() must be the file just created"
      );
    }
  }

  @Test
  @Disabled("Fails currently")
  public void mostRecentFileIsIndeedMostRecentEvenWithinMillisecond() throws IOException {
    final Path dir = Files.createTempDirectory(temporaryDirectory, "");
    final long nowMs = System.currentTimeMillis();

    final FileSetLimiter fileSetLimiter = FileSetLimiter.inDirectory(dir)
      .withBaseNameAndDateFormatSuffix("my-file.log", "yyyy-MM-dd-HH-mm-ss")
      .withMaxFilesToKeep(MAX_FILES_TO_KEEP);

    for (int filesCreated = 1; filesCreated <= 4 * MAX_FILES_TO_KEEP; filesCreated++) {
      final Clock clock = clockPositionedAt(nowMs + SECONDS.toMillis(filesCreated));
      for (int subMillisAttempt = 0; subMillisAttempt < 2; subMillisAttempt++) {

        final Path fileJustCreated = fileSetLimiter.createNewFile(clock);

        assertEquals(
          fileJustCreated,
          fileSetLimiter.mostRecentFile().get(),
          ".mostRecentFile() must be the file just created"
        );
      }
    }
  }

  @Test
  public void uniqueFileNamesCreatedIfCalledMoreThanOnceInASecond() throws IOException, ParseException {
    final Path dir = Files.createTempDirectory(temporaryDirectory, "");

    final String dateTimeFormat = "yyyy-MM-dd-HH-mm-ss";
    final String dateAsString = "2022-11-04-21-08-13";

    final Date parsedDateTime = new SimpleDateFormat(dateTimeFormat)
      .parse(dateAsString);
    final Clock clock = clockPositionedAt(parsedDateTime.getTime());

    for (int i = 0; i < 100; i++) {
      final Path path = FileSetLimiter.inDirectory(dir)
        .withBaseNameAndDateFormatSuffix("my-file.log", dateTimeFormat)
        .withMaxFilesToKeep(MAX_FILES_TO_KEEP)
        .createNewFile(clock);

      Assertions.assertThat(path.getFileName().toString())
        .describedAs("Created file should have name [my-file." + dateAsString + ".<i>.log]")
        .startsWith("my-file." + dateAsString + ".log");
    }
  }

  @NotNull
  private static Clock clockPositionedAt(final long nowMs) {
    return Clock.fixed(
      Instant.ofEpochMilli(nowMs),
      ZoneId.systemDefault()
    );
  }
}