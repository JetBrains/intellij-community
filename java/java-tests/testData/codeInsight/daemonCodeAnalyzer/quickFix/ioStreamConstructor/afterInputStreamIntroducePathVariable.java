// "Replace with 'Files.newInputStream()'|->Replace all 2 occurrences" "true-preview"
import java.io.*;
import java.nio.file.*;

class Foo {
  void test(String str) {
      Path path = Paths.get(str);
      try (InputStream is = Files.newInputStream(path)) {
    } catch (IOException e) {
      throw new RuntimeException(e);
    }
    try (InputStream is = Files.newInputStream(path)) {
    } catch (IOException e) {
      throw new RuntimeException(e);
    }
  }
}
