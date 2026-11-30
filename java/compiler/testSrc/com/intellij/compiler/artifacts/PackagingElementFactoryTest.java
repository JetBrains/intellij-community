package com.intellij.compiler.artifacts;

import com.intellij.packaging.elements.CompositePackagingElement;
import com.intellij.packaging.elements.PackagingElement;
import com.intellij.packaging.elements.PackagingElementFactory;
import com.intellij.testFramework.junit5.TestApplication;
import org.junit.jupiter.api.Test;

import static com.intellij.compiler.artifacts.ArtifactsTestFixture.assertLayout;
import static org.junit.jupiter.api.Assertions.assertSame;

@TestApplication
public class PackagingElementFactoryTest {
  @Test
  public void testDirectory() {
    final CompositePackagingElement<?> root = createRoot();

    assertSame(root, dir(root, ""));
    assertSame(root, dir(root, "/"));
    assertLayout(root, "root/\n");

    assertLayout(dir(root, "sub"), "sub/\n");
    assertLayout(root, """
      root/
       sub/
      """);

    assertLayout(dir(root, "/sub/subsub"), "subsub/\n");
    assertLayout(root, """
      root/
       sub/
        subsub/
      """);

    dir(root, "/sub2/sub3/");
    assertLayout(root, """
      root/
       sub/
        subsub/
       sub2/
        sub3/
      """);
  }

  @Test
  public void testArchive() {
    final CompositePackagingElement<?> root = createRoot();
    final CompositePackagingElement<?> archive = archive(root, "/a/out.jar");
    assertLayout(archive, "out.jar\n");
    assertLayout(root, """
      root/
       a/
        out.jar
      """);
  }
  
  @Test
  public void testFileCopy() {
    assertLayout(file("/", "/temp/file.txt"), "file:/temp/file.txt\n");
    assertLayout(file("/xxx/yyy/", "/temp/file.txt"), """
      xxx/
       yyy/
        file:/temp/file.txt
      """);
  }

  @Test
  public void testDirectoryCopy() {
    assertLayout(dir("/", "/temp/dir"), "dir:/temp/dir");
    assertLayout(dir("/aaa/bbb", "/temp/dir"), """
      aaa/
       bbb/
        dir:/temp/dir""");
  }

  private static CompositePackagingElement<?> dir(final CompositePackagingElement<?> root, final String relativePath) {
    return getFactory().getOrCreateDirectory(root, relativePath);
  }

  private static CompositePackagingElement<?> archive(final CompositePackagingElement<?> root, final String relativePath) {
    return getFactory().getOrCreateArchive(root, relativePath);
  }

  private static PackagingElement<?> file(String outputPath, String filePath) {
    return getFactory().createFileCopyWithParentDirectories(filePath, outputPath);
  }

  private static PackagingElement<?> dir(String outputPath, String filePath) {
    return getFactory().createDirectoryCopyWithParentDirectories(filePath, outputPath);
  }

  private static CompositePackagingElement<?> createRoot() {
    return getFactory().createDirectory("root");
  }

  protected static PackagingElementFactory getFactory() {
    return PackagingElementFactory.getInstance();
  }
}
