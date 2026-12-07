package fleet.util.test

import fleet.util.UniqueNameBuilder
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Test copied from intellij tests on UniquerNameBuilder
 */
class UniqueNameBuilderTest {
  @Test
  fun testSimple() {
    val builder = UniqueNameBuilder<String>("", "/")
    builder.addPath("A", "/Users/yole/idea/foo/bar.java")
    builder.addPath("B", "/Users/yole/idea/baz/bar.java")
    assertEquals("foo/bar.java", builder.getShortPath("A"))
  }

  @Test
  fun testTwoLevel() {
    val builder = UniqueNameBuilder<String>("", "/")
    builder.addPath("A", "/Users/yole/idea/foo/buy/index.html")
    builder.addPath("B", "/Users/yole/idea/bar/buy/index.html")
    assertEquals("foo/\u2026/index.html", builder.getShortPath("A"))
  }

  @Test
  fun testThreeLevel() {
    val builder = UniqueNameBuilder<String>("", "/")
    builder.addPath("A", "/Users/yole/idea/foo/before/somedir/index.html")
    builder.addPath("A2", "/Users/yole/idea/foo/after/somedir/index.html")
    builder.addPath("A3", "/Users/yole/fabrique/foo/before/somedir/index.html")
    builder.addPath("B", "/Users/yole/idea/bar/before/somedir/index.html")
    builder.addPath("B2", "/Users/yole/idea/bar/after/somedir/index.html")
    builder.addPath("B3", "/Users/yole/fabrique/bar/after/somedir/index.html")

    assertEquals("idea/foo/before/\u2026/index.html", builder.getShortPath("A"))

    assertEquals("idea/foo/after/\u2026/index.html", builder.getShortPath("A2"))
    assertEquals("fabrique/foo/before/\u2026/index.html", builder.getShortPath("A3"))

    assertEquals("idea/bar/before/\u2026/index.html", builder.getShortPath("B"))
    assertEquals("idea/bar/after/\u2026/index.html", builder.getShortPath("B2"))
    assertEquals("fabrique/bar/after/\u2026/index.html", builder.getShortPath("B3"))
  }

  @Test
  fun testSeparator() {
    val builder = UniqueNameBuilder<String>("", "\\")
    builder.addPath("A", "/Users/yole/idea/foo/buy/index.html")
    builder.addPath("B", "/Users/yole/idea/bar/buy/index.html")
    assertEquals("foo\\\u2026\\index.html", builder.getShortPath("A"))
  }

  @Test
  fun testRoot() {
    var builder = UniqueNameBuilder<String>("/Users/yole/idea", "/")
    builder.addPath("A", "/Users/yole/idea/build/scripts/layouts.gant")
    builder.addPath("B", "/Users/yole/idea/community/build/scripts/layouts.gant")
    assertEquals("build/\u2026/layouts.gant", builder.getShortPath("A"))
    assertEquals("community/\u2026/layouts.gant", builder.getShortPath("B"))

    builder = UniqueNameBuilder("", "/")
    builder.addPath("A", "build/scripts/layouts.gant")
    builder.addPath("B", "community/build/scripts/layouts.gant")
    assertEquals("build/\u2026/layouts.gant", builder.getShortPath("A"))
    assertEquals("community/\u2026/layouts.gant", builder.getShortPath("B"))
  }

  @Test
  fun testShortenNames() {
    val builder = UniqueNameBuilder<String>("/Users/yole/idea", "/")
    builder.addPath("A", "/Users/yole/idea/build/scripts/layouts.gant")
    builder.addPath("B", "/Users/yole/idea/community/build/scripts/layouts.gant")
    assertEquals("build/\u2026/layouts.gant", builder.getShortPath("A"))
    assertEquals("community/\u2026/layouts.gant", builder.getShortPath("B"))
  }

  @Test
  fun testShortenNamesUnique() {
    val builder = UniqueNameBuilder<String>("/Users/yole/idea", "/")
    builder.addPath("A", "/Users/yole/idea/pycharm/download/index.html")
    builder.addPath("B", "/Users/yole/idea/pycharm/documentation/index.html")
    builder.addPath("C", "/Users/yole/idea/fabrique/download/index.html")
    assertEquals("pycharm/download/index.html", builder.getShortPath("A"))
    assertEquals("pycharm/documentation/index.html", builder.getShortPath("B"))
    assertEquals("fabrique/download/index.html", builder.getShortPath("C"))
  }

  @Test
  fun testShortenNamesUnique2() {
    val builder = UniqueNameBuilder<String>("/Users/yole/idea", "/")
    builder.addPath("A", "source/components/views/something/tmpl/default.php")
    builder.addPath("B", "source/components/views/something_else/tmpl/default.php")
    assertEquals("something/\u2026/default.php", builder.getShortPath("A"))
    assertEquals("something_else/\u2026/default.php", builder.getShortPath("B"))
  }

  @Test
  fun testFilesWithoutExtensions() {
    val builder = UniqueNameBuilder<String>("", "/")
    builder.addPath("A", "foo/.htaccess")
    builder.addPath("B", "bar/.htaccess")
    val shortPath = builder.getShortPath("A")
    assertEquals("foo/.htaccess", shortPath)
    assertEquals("foo/.htaccess", hideKnownExtensions(shortPath, builder.separator))
  }

  private fun hideKnownExtensions(result: String, separator: String): String {
    val withoutExtension = result.substringBeforeLast('.')
    return if (!withoutExtension.isEmpty() && !withoutExtension.endsWith(separator)) withoutExtension else result
  }
}


