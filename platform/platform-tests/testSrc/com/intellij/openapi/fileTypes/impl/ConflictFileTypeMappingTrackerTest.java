// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.fileTypes.impl;

import com.intellij.ide.highlighter.custom.SyntaxTable;
import com.intellij.ide.plugins.IdeaPluginDescriptorImpl;
import com.intellij.ide.plugins.PluginDescriptorLoadUtilsKt;
import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.extensions.PluginDescriptor;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.fileTypes.ExtensionFileNameMatcher;
import com.intellij.openapi.fileTypes.FileType;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings("SuspiciousPackagePrivateAccess")
public class ConflictFileTypeMappingTrackerTest {
  @Test
  public void testEveryPossibleFriggingCombination() {
    IdeaPluginDescriptorImpl bundled1 = createDescriptor(PluginId.getId("bundled1"), "JetBrains", true);
    IdeaPluginDescriptorImpl bundled2 = createDescriptor(PluginId.getId("bundled2"), "JetBrains", true);
    IdeaPluginDescriptorImpl bundledFromOtherVendor = createDescriptor(PluginId.getId("bundled3"), "JetBrains, Google", true);
    IdeaPluginDescriptorImpl core = createDescriptor(PluginManagerCore.CORE_ID, "JetBrains", true);
    IdeaPluginDescriptorImpl user1 = createDescriptor(PluginId.getId("user1"), "JetBrains", false);
    IdeaPluginDescriptorImpl user2 = createDescriptor(PluginId.getId("user2"), "JetBrains", false);

    assertConflict(bundled1, bundled2, false, false);
    assertConflict(bundled1, core, false, true);
    assertConflict(bundled1, user1, true, true);
    // plugin (even bundled) should win over core
    assertConflict(core, bundled1, true, true);
    assertConflict(core, user1, true, true);
    assertConflict(user1, bundled1, false, true);
    assertConflict(user1, core, false, true);
    assertConflict(user1, user2, true, false);

    // if both bundled, should win the bundle from other vendor as more specific
    // see the case "Image" plugin vs "Adobe Photoshop" from Android
    assertConflict(bundled1, bundledFromOtherVendor, true, true);
    assertConflict(bundledFromOtherVendor, bundled1, false, true);
  }

  @Test
  public void testConflictActionsDistinguishFileTypesWithSameDisplayName() {
    IdeaPluginDescriptorImpl firstPlugin = createDescriptor(PluginId.getId("first.plugin"), "JetBrains", true);
    IdeaPluginDescriptorImpl secondPlugin = createDescriptor(PluginId.getId("second.plugin"), "JetBrains", true);
    FileTypeManagerImpl.FileTypeWithDescriptor first = new FileTypeManagerImpl.FileTypeWithDescriptor(
      createFakeType("first.header", "C/C++ Header"), firstPlugin);
    FileTypeManagerImpl.FileTypeWithDescriptor second = new FileTypeManagerImpl.FileTypeWithDescriptor(
      createFakeType("second.header", "C/C++ Header"), secondPlugin);

    ConflictingFileTypeMappingTracker.ResolveConflictResult result = ConflictingFileTypeMappingTracker.resolveConflict(
      new ExtensionFileNameMatcher("inc"), first, second);
    assertFalse(result.approved());
    assertSame(first, result.resolved());
    assertTrue(result.notification().contains("*.inc"), result.notification());
    assertFalse(result.explanation().contains("*.inc"), result.explanation());

    ConflictingFileTypeMappingTracker.ConflictChoices choices = ConflictingFileTypeMappingTracker.getConflictChoices(first, second, result);
    assertSame(first, choices.winner());
    assertSame(second, choices.loser());
    ConflictingFileTypeMappingTracker.ConflictActionTexts texts = ConflictingFileTypeMappingTracker.getConflictActionTexts(choices);
    assertTrue(texts.confirm().contains(firstPlugin.getName()), texts.confirm());
    assertTrue(texts.revert().contains(secondPlugin.getName()), texts.revert());
    assertTrue(texts.editResolved().contains(firstPlugin.getName()), texts.editResolved());
    assertTrue(texts.editLosing().contains(secondPlugin.getName()), texts.editLosing());
    assertFalse(texts.editResolved().equals(texts.editLosing()));
  }

  @Test
  public void testBundledPhpConflictKeepsCppAndOffersPhp() {
    IdeaPluginDescriptorImpl cppPlugin = createDescriptor(PluginId.getId("cpp.plugin"), "JetBrains", true);
    IdeaPluginDescriptorImpl phpPlugin = createDescriptor(PluginId.getId("php.plugin"), "JetBrains", true);
    FileTypeManagerImpl.FileTypeWithDescriptor cpp = new FileTypeManagerImpl.FileTypeWithDescriptor(
      createFakeType("CPP_HEADER", "C/C++ Header"), cppPlugin);
    FileTypeManagerImpl.FileTypeWithDescriptor php = new FileTypeManagerImpl.FileTypeWithDescriptor(
      createFakeType("PHP", "PHP"), phpPlugin);

    ConflictingFileTypeMappingTracker.ResolveConflictResult result = ConflictingFileTypeMappingTracker.resolveConflict(
      new ExtensionFileNameMatcher("inc"), cpp, php);
    assertFalse(result.approved());

    ConflictingFileTypeMappingTracker.ConflictChoices choices = ConflictingFileTypeMappingTracker.getConflictChoices(cpp, php, result);
    assertSame(cpp, choices.winner());
    assertSame(php, choices.loser());
    assertNotSame(choices.winner(), choices.loser());

    ConflictingFileTypeMappingTracker.ConflictActionTexts texts = ConflictingFileTypeMappingTracker.getConflictActionTexts(choices);
    assertTrue(texts.confirm().contains("C/C++ Header"), texts.confirm());
    assertTrue(texts.revert().contains("PHP"), texts.revert());
  }

  private static void assertConflict(@NotNull PluginDescriptor oldDescriptor,
                                     @NotNull PluginDescriptor newDescriptor,
                                     boolean expectedResolveToNew,
                                     boolean expectedApprove) {
    FileType oldFileType = createFakeType("old");
    FileType newFileType = createFakeType("new");
    ExtensionFileNameMatcher matcher = new ExtensionFileNameMatcher("wow");
    ConflictingFileTypeMappingTracker.ResolveConflictResult result;
    FileTypeManagerImpl.FileTypeWithDescriptor oldFtd = new FileTypeManagerImpl.FileTypeWithDescriptor(oldFileType, oldDescriptor);
    FileTypeManagerImpl.FileTypeWithDescriptor newFtd = new FileTypeManagerImpl.FileTypeWithDescriptor(newFileType, newDescriptor);
    result = ConflictingFileTypeMappingTracker.resolveConflict(matcher, oldFtd, newFtd);
    assertSame(expectedResolveToNew ? newFileType : oldFileType, result.resolved().fileType());
    assertEquals(expectedApprove, result.approved());
  }

  @NotNull
  private static FileType createFakeType(@NotNull String name) {
    return createFakeType(name, name);
  }

  @NotNull
  private static FileType createFakeType(@NotNull String name, @NotNull String displayName) {
    AbstractFileType oldFileType = new AbstractFileType(new SyntaxTable()){
      @Override
      public @NotNull String getDisplayName() {
        return displayName;
      }

      @Override
      public String toString() {
        return name;
      }
    };
    oldFileType.setName(name);
    return oldFileType;
  }

  private static @NotNull IdeaPluginDescriptorImpl createDescriptor(@NotNull PluginId id, @NotNull String vendor, boolean isBundled) {
    @Language("XML")
    String input = "<idea-plugin>" +
                   "  <name>" + id.getIdString() + "</name>" +
                   "  <vendor>" + vendor + "</vendor>" +
                   "</idea-plugin>";
    return PluginDescriptorLoadUtilsKt.readDescriptorFromBytesForTest(Path.of(""), isBundled, input.getBytes(StandardCharsets.UTF_8), id);
  }
}
