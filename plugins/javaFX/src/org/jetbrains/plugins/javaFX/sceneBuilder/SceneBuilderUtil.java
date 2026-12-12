// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.javaFX.sceneBuilder;

import com.intellij.jarRepository.JarRepositoryManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.util.PathUtil;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.javaFX.fxml.JavaFxCommonNames;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.stream.Stream;

final class SceneBuilderUtil {
  private static final Logger LOG = Logger.getInstance(SceneBuilderUtil.class);

  static final String SCENE_BUILDER_VERSION = "11.0.6";
  static final String JAVAFX_VERSION = "17.0.12";
  static final String SCENE_BUILDER_KIT_FULL_NAME = "scenebuilderkit-" + SCENE_BUILDER_VERSION + ".jar";

  public static final String[] JAVAFX_ARTIFACTS = {
    "javafx-fxml",
    "javafx-controls",
    "javafx-graphics",
    "javafx-base",
    "javafx-swing",
    "javafx-media",
    "javafx-web",
  };

  private static final String SCENE_BUILDER_KIT_CLASS = "com.oracle.javafx.scenebuilder.kit.editor.EditorController";

  /**
   * The text of the JavaFX startup failure of each class loader. The guard is the monitor of {@link SceneBuilderUtil}.
   * The value is a text and not the exception, because the exception keeps its class loader alive.
   */
  private static final Map<ClassLoader, String> ourJavaFxStartupFailures = new WeakHashMap<>();

  /**
   * Creates the class loader of the scene builder and starts the JavaFX platform from it.
   * A {@code JFXPanel} that the EDT creates later then does not wait for the JavaFX toolkit.
   *
   * @throws ClassNotFoundException if the class loader has no Scene Builder Kit. JavaFX then does not start.
   */
  @RequiresBackgroundThread
  static @NotNull URLClassLoader prepareJavaFx(@NotNull Project project) throws ReflectiveOperationException {
    var loader = SceneBuilderClassLoaderService.getInstance().getOrCreateLoader(() -> createClassLoader(project));
    // The kit download replaces the class loader. JavaFX cannot start in the new class loader,
    // because its native libraries stay bound to the first class loader that starts JavaFX.
    loader.loadClass(SCENE_BUILDER_KIT_CLASS);
    startJavaFxPlatform(loader);
    return loader;
  }

  /**
   * Synchronized, so that a concurrent caller returns only after the JavaFX toolkit has started.
   * After a failed start, each later call for the same class loader fails at once.
   * A second start in that class loader does not fail, but a {@code JFXPanel} then can wait for the toolkit forever.
   */
  private static synchronized void startJavaFxPlatform(@NotNull ClassLoader loader) throws ReflectiveOperationException {
    var failure = ourJavaFxStartupFailures.get(loader);
    if (failure != null) {
      throw new IllegalStateException("JavaFX failed to start: " + failure);
    }
    var startup = loader.loadClass("javafx.application.Platform").getMethod("startup", Runnable.class);
    try {
      startup.invoke(null, (Runnable)() -> {});
    }
    catch (InvocationTargetException e) {
      // IllegalStateException: the JavaFX toolkit is already running
      if (e.getCause() instanceof IllegalStateException) return;
      ourJavaFxStartupFailures.put(loader, String.valueOf(e.getCause()));
      throw e;
    }
  }

  @RequiresEdt
  static @NotNull SceneBuilder create(@NotNull URL url,
                                      @NotNull Project project,
                                      @NotNull EditorCallback editorCallback,
                                      @NotNull URLClassLoader loader) throws ReflectiveOperationException {
    //noinspection unchecked
    Class<SceneBuilder> java11Class =
      (Class<SceneBuilder>)loader.loadClass("org.jetbrains.plugins.javaFX.sceneBuilder.SceneBuilderImpl");
    Constructor<SceneBuilder> constructor = java11Class.getConstructor(URL.class, Project.class, EditorCallback.class, ClassLoader.class);
    return constructor.newInstance(url, project, editorCallback, loader);
  }

  private static URLClassLoader createClassLoader(@NotNull Project project) {
    return new URLClassLoader(getLibUrls(project), SceneBuilderUtil.class.getClassLoader());
  }

  public static void updateLoader() {
    SceneBuilderClassLoaderService.getInstance().resetLoader();
  }

  /**
   * Checks whether the class loader of the scene builder finds JavaFX, in the IDE runtime or in the downloaded libraries.
   */
  static boolean isJavaFxAvailable() {
    ClassLoader loader = SceneBuilderClassLoaderService.getInstance().getLoaderIfCreated();
    if (loader == null) {
      loader = SceneBuilderUtil.class.getClassLoader();
    }
    try {
      Class.forName(JavaFxCommonNames.JAVAFX_SCENE_NODE, false, loader);
      return true;
    }
    catch (ClassNotFoundException e) {
      return false;
    }
  }

  private static URL[] getLibUrls(@NotNull Project project) {
    try {
      final Path javaFxJar = Paths.get(PathUtil.getJarPathForClass(SceneBuilderUtil.class));
      boolean isDevMode = Files.isDirectory(javaFxJar);
      final Path sceneBuilder = getSceneBuilder11Path();
      final Path sceneBuilderImpl = getJarPath(isDevMode ? "intellij.javaFX.sceneBuilder" : "intellij.javaFX.sceneBuilder.jar", javaFxJar);

      try {
        Class.forName(JavaFxCommonNames.JAVAFX_SCENE_NODE);
      }
      catch (ClassNotFoundException e) {
        try {
          List<URL> urls = new ArrayList<>();
          urls.add(sceneBuilder.toUri().toURL());
          urls.add(sceneBuilderImpl.toUri().toURL());
          addJavafxFromLocalRepository(urls, project);

          return urls.toArray(new URL[0]);
        }
        catch (IOException ignored) {
          //keep only scene builder in classloader
        }
      }

      return new URL[]{sceneBuilder.toUri().toURL(), sceneBuilderImpl.toUri().toURL()};
    }
    catch (IOException e) {
      LOG.warn(e);
    }
    return new URL[]{};
  }

  private static void addJavafxFromLocalRepository(@NotNull List<URL> urls, @NotNull Project project) throws IOException {
    Path localRepositoryPath = JarRepositoryManager.getJPSLocalMavenRepositoryForIdeaProject(project);
    Path javaFx = localRepositoryPath.resolve("org").resolve("openjfx");

    for (String artifact : JAVAFX_ARTIFACTS) {
      Path path2Artifact = javaFx.resolve(artifact).resolve(JAVAFX_VERSION);

      try (Stream<Path> artifacts = Files.list(path2Artifact)) {
        List<Path> paths = artifacts
          .filter(path -> {
            String name = path.getFileName().toString();
            return name.startsWith(artifact + "-" + JAVAFX_VERSION) && name.endsWith(".jar"); //include os-specific jars
          }).toList();

        for (Path path : paths) {
          urls.add(path.toUri().toURL());
        }
      }
    }
  }

  static Path getSceneBuilder11Path() {
    return Paths.get(PathManager.getConfigDir().toString(), "plugins", "javaFX", "rt", SCENE_BUILDER_VERSION)
      .resolve(SCENE_BUILDER_KIT_FULL_NAME);
  }

  private static Path getJarPath(@NotNull String relativePath, @NotNull Path javafxRuntimePath) {
    return javafxRuntimePath.getParent().resolve(relativePath);
  }
}