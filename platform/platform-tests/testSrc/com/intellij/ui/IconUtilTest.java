// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui;

import com.intellij.icons.AllIcons;
import com.intellij.ide.FileIconPatcher;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.IconLoader;
import com.intellij.openapi.util.Iconable;
import com.intellij.openapi.util.LastComputedIconCache;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.icons.CoreIconManager;
import com.intellij.ui.icons.IconWithOverlay;
import com.intellij.util.FileContentUtilCore;
import com.intellij.util.IconUtil;
import com.intellij.util.PlatformIcons;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.Icon;
import javax.swing.JLabel;
import java.awt.Graphics;
import java.awt.Shape;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.intellij.testFramework.EdtTestUtil.runInEdtAndGet;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class IconUtilTest {
  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<Module> moduleFixture = moduleFixture(projectFixture);
  private final TestFixture<Path> tempDirFixture = tempPathFixture();

  @BeforeEach
  public void setUp() {
    // ensure that IconLoader will not use a fake empty icon
    IconManager.Companion.activate(new CoreIconManager());
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get());
  }

  @AfterEach
  public void tearDown() {
    IconManager.Companion.deactivate();
    IconLoader.INSTANCE.clearCacheInTests();
  }

  @Test
  public void testIconDeferrerDoesNotDeferIconsAdInfinitum() throws IOException {
    Project project = projectFixture.get();
    VirtualFile file = createChildData(getVirtualFile(tempDirFixture.get()), "test.txt", "hkjh");
    // the new temp dir starts a dumb mode, and its end changes the PSI modification count in the key of the icon cache
    IndexingTestUtil.waitUntilIndexesAreReady(project);

    Icon icon = ReadAction.computeBlocking(() -> IconUtil.getIcon(file, Iconable.ICON_FLAG_VISIBILITY, project));
    assertTrue(icon instanceof DeferredIcon);

    Graphics g = IconTestUtil.createMockGraphics();
    runInEdtAndWait(() -> {
      // force to eval
      icon.paintIcon(new JLabel(), g, 0, 0);
      PlatformTestUtil.waitWithEventsDispatching("The deferred icon is not evaluated", ((DeferredIcon)icon)::isDone, 10);
    });

    Icon icon2 = ReadAction.computeBlocking(() -> IconUtil.getIcon(file, Iconable.ICON_FLAG_VISIBILITY, project));
    assertThat(icon2).isNotInstanceOf(DeferredIcon.class);
    assertThat(icon).isNotSameAs(icon2);

    runInEdtAndWait(() -> FileContentUtilCore.reparseFiles(file));
    Icon icon3 = ReadAction.computeBlocking(() -> IconUtil.getIcon(file, Iconable.ICON_FLAG_VISIBILITY, project));
    assertThat(icon2).isNotSameAs(icon3);
  }

  @Test
  public void testLockedPatchSmallIconAppliedOnlyOnceToJavaFile() throws IOException {
    Path dir = Files.createDirectories(tempDirFixture.get().resolve("my"));
    VirtualFile sourceRoot = getVirtualFile(dir);
    PsiTestUtil.addSourceRoot(moduleFixture.get(), sourceRoot);
    VirtualFile file = createChildData(sourceRoot, "X.java", null);

    assertJustOneLockedIcon(file);
  }

  private void assertJustOneLockedIcon(@NotNull VirtualFile file) throws IOException {
    if (!Registry.is("ide.locked.icon.enabled", false)) return;
    Project project = projectFixture.get();

    LastComputedIconCache.clear(file);
    WriteCommandAction.runWriteCommandAction(project, (ThrowableComputable<Void, IOException>)() -> {
      file.setBinaryContent("class X {}".getBytes(StandardCharsets.UTF_8));
      file.setWritable(false);
      return null;
    });
    // write actions
    runInEdtAndWait(() -> {
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    });

    try {
      List<Icon> icons = runInEdtAndGet(() -> IconTestUtil.renderDeferredIcon(IconUtil.getIcon(file, -1, project)));
      List<Icon> result = new ArrayList<>();
      for (Icon icon : icons) {
        if (IconTestUtil.unwrapIcon(icon) == PlatformIcons.LOCKED_ICON) {
          result.add(icon);
        }
      }
      assertThat(result).hasSize(1);
    }
    finally {
      WriteCommandAction.runWriteCommandAction(project, (ThrowableComputable<Void, IOException>)() -> {
        file.setWritable(true);
        return null;
      });
    }
  }

  @Test
  public void testLockedPatchSmallIconAppliedOnlyOnceToTxtFile() throws IOException {
    Path dir = Files.createDirectories(tempDirFixture.get().resolve("my"));
    VirtualFile sourceRoot = getVirtualFile(dir);
    VirtualFile file = createChildData(sourceRoot, "X.txt", null);
    PsiTestUtil.addSourceRoot(moduleFixture.get(), sourceRoot);

    assertJustOneLockedIcon(file);
  }

  @Test
  public void testIconPatchersWorkForPsiItems(@TestDisposable Disposable disposable) throws IOException {
    Project testProject = projectFixture.get();
    FileIconPatcher.EP_NAME.getPoint().registerExtension(new FileIconPatcher() {
      @Override
      public @NotNull Icon patchIcon(@NotNull Icon icon, @NotNull VirtualFile file, int flags, @Nullable Project project) {
        return new IconWithOverlay(icon, AllIcons.Actions.Scratch) {
          @Override
          public @Nullable Shape getOverlayShape(int x, int y) {
            return null;
          }
        };
      }
    }, disposable);

    Path dir = Files.createDirectories(tempDirFixture.get().resolve("my"));
    VirtualFile vDir = getVirtualFile(dir);
    VirtualFile vFile = createChildData(vDir, "X.txt", null);
    IndexingTestUtil.waitUntilIndexesAreReady(testProject);

    int flags = 0;
    Icon psiDirIcon = ReadAction.computeBlocking(() -> {
      PsiDirectory psiDir = PsiManager.getInstance(testProject).findDirectory(vDir);
      return psiDir.getIcon(flags);
    });
    Icon psiFileIcon = ReadAction.computeBlocking(() -> {
      PsiFile psiFile = PsiManager.getInstance(testProject).findFile(vFile);
      return psiFile.getIcon(flags);
    });
    Icon vDirIcon = ReadAction.computeBlocking(() -> IconUtil.computeFileIcon(vDir, flags, testProject));
    Icon vFileIcon = ReadAction.computeBlocking(() -> IconUtil.computeFileIcon(vFile, flags, testProject));

    runInEdtAndWait(() -> {
      IconTestUtil.renderDeferredIcon(psiDirIcon);
      IconTestUtil.renderDeferredIcon(psiFileIcon);
    });

    assertThat(runInEdtAndGet(() -> IconTestUtil.renderDeferredIcon(psiDirIcon)))
      .as("dir icons do not match")
      .containsExactlyInAnyOrderElementsOf(runInEdtAndGet(() -> IconTestUtil.renderDeferredIcon(vDirIcon)));
    assertThat(runInEdtAndGet(() -> IconTestUtil.renderDeferredIcon(psiFileIcon)))
      .as("file icons do not match")
      .containsExactlyInAnyOrderElementsOf(runInEdtAndGet(() -> IconTestUtil.renderDeferredIcon(vFileIcon)));
  }

  private static @NotNull VirtualFile getVirtualFile(@NotNull Path path) {
    VirtualFile file = StandardFileSystems.local().refreshAndFindFileByPath(path.toString());
    assertThat(file).as(path.toString()).isNotNull();
    return file;
  }

  private static @NotNull VirtualFile createChildData(@NotNull VirtualFile dir, @NotNull String name, @Nullable String text) throws IOException {
    return WriteAction.computeAndWait(() -> {
      VirtualFile file = dir.createChildData(dir, name);
      if (text != null) {
        file.setBinaryContent(text.getBytes(StandardCharsets.UTF_8));
      }
      return file;
    });
  }
}
