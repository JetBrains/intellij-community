// "Replace with 'Files.newInputStream()'|->Replace all 2 occurrences" "true-preview"
import java.io.*;
import java.nio.file.*;

class Foo {
  void test(String str) {
    try (InputStream is = new File<caret>InputStream(str)) {
    } catch (IOException e) {
      throw new RuntimeException(e);
    }
    try (InputStream is = Files.newInputStream(Paths.get(str))) {
    } catch (IOException e) {
      throw new RuntimeException(e);
    }
  }
}
