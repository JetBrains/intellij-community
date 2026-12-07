import java.util.function.Consumer;

public class Foo {
  public void foo() {
    bar(_ -> <caret>{});
  }
  public void bar(Consumer<Void> consumer) {
  }
}