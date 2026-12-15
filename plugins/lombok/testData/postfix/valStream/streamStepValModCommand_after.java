import java.io.File;
import java.util.List;

public class Foo {
    List<Integer> foo(List<File> files) {
        return files.stream().map(File::getName).map(name -> name.length()).toList();
    }
}
