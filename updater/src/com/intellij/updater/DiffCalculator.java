// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.updater;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class DiffCalculator {
  public static Result calculate(
    Map<String, Long> oldChecksums,
    Map<String, Long> newChecksums,
    Set<String> critical,
    Set<String> optional,
    boolean lookForMoved
  ) {
    var commonFiles = collect(oldChecksums, newChecksums, critical, true);
    var filesToDelete = withAllRemoved(oldChecksums, newChecksums);

    var toUpdate = collect(oldChecksums, newChecksums, critical, false);
    var toCreate = withAllRemoved(newChecksums, oldChecksums);

    var filesToCreate = lookForMoved ? new LinkedHashMap<String, Long>() : toCreate;
    var filesToUpdate = new LinkedHashMap<String, Update>();
    for (var update : toUpdate.entrySet()) {
      if (Digester.isSymlink(update.getValue()) || Digester.isSymlink(newChecksums.get(update.getKey()))) {
        filesToDelete.put(update.getKey(), update.getValue());
        filesToCreate.put(update.getKey(), Digester.INVALID);
      }
      else {
        filesToUpdate.put(update.getKey(), new Update(update.getKey(), update.getValue(), false));
      }
    }

    if (lookForMoved) {
      var byContent = groupFilesByContent(filesToDelete);
      var byName = groupFilesByName(filesToDelete);

      for (var create : toCreate.entrySet()) {
        if (Digester.isFile(create.getValue())) {
          var sameContent = byContent.get(create.getValue());
          var source = findBestCandidateForMove(sameContent, create.getKey(), optional);
          var move = true;

          if (source == null) {
            var sameName = byName.get(Path.of(create.getKey()).getFileName().toString());
            source = findBestCandidateForMove(sameName, create.getKey(), optional);
            move = false;
          }

          if (source != null && !critical.contains(source)) {
            filesToUpdate.put(create.getKey(), new Update(source, filesToDelete.get(source), move));
            continue;
          }
        }

        filesToCreate.put(create.getKey(), create.getValue());
      }
    }

    return new Result(filesToDelete, filesToCreate, filesToUpdate, commonFiles);
  }

  private static int compareRootFolders(String[] dirs, String[] others) {
    var matches = 0;
    for (int i = 0; i < dirs.length && i < others.length; i++) {
      if (dirs[i].equals(others[i])) {
        matches = i + 1;
      }
      else {
        break;
      }
    }
    return matches;
  }

  private static String findBestCandidateForMove(List<String> paths, String path, Set<String> optional) {
    if (paths == null) return null;

    var mandatory = !optional.contains(path);
    var best = "";

    var dirs = path.split("/");
    var common = 0;
    for (var other : paths) {
      if (mandatory && optional.contains(other)) continue;  // mandatory targets must not use optional sources
      var others = other.split("/");
      for (int i = 0; i < dirs.length && i < others.length; i++) {
        if (dirs[dirs.length - i - 1].equals(others[others.length - i - 1])) {
          if (i + 1 > common) {
            best = other;
            common = i + 1;
          }
          // check root folders of candidates with the same matches
          else if (i + 1 == common && compareRootFolders(dirs, best.split("/")) < compareRootFolders(dirs, other.split("/"))) {
            best = other;
          }
        }
        else {
          break;
        }
      }
    }

    return !best.isEmpty() ? best : null;
  }

  public static Map<Long, List<String>> groupFilesByContent(Map<String, Long> map) {
    var result = new HashMap<Long, List<String>>();
    for (var entry : map.entrySet()) {
      var path = entry.getKey();
      if (Digester.isFile(entry.getValue())) {
        var hash = entry.getValue();
        result.computeIfAbsent(hash, k -> new LinkedList<>()).add(path);
      }
    }
    return result;
  }

  private static Map<String, List<String>> groupFilesByName(Map<String, Long> map) {
    var result = new HashMap<String, List<String>>();
    for (var entry : map.entrySet()) {
      var path = entry.getKey();
      if (Digester.isFile(entry.getValue())) {
        var name = Path.of(path).getFileName().toString();
        result.computeIfAbsent(name, k -> new LinkedList<>()).add(path);
      }
    }
    return result;
  }

  private static Map<String, Long> withAllRemoved(Map<String, Long> from, Map<String, Long> toRemove) {
    var result = new LinkedHashMap<>(from);
    result.keySet().removeAll(toRemove.keySet());
    return result;
  }

  private static Map<String, Long> collect(Map<String, Long> older, Map<String, Long> newer, Set<String> critical, boolean equal) {
    var result = new LinkedHashMap<String, Long>();
    for (var each : newer.entrySet()) {
      var file = each.getKey();
      var oldChecksum = older.get(file);
      var newChecksum = newer.get(file);
      if (oldChecksum != null && newChecksum != null && (oldChecksum.equals(newChecksum) && !critical.contains(file)) == equal) {
        result.put(file, oldChecksum);
      }
    }
    return result;
  }

  public record Update(String source, long checksum, boolean move) { }

  public record Result(
    Map<String, Long> filesToDelete,
    Map<String, Long> filesToCreate,
    Map<String, Update> filesToUpdate,
    Map<String, Long> commonFiles
  ) { }
}
