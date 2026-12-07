import java.util.function.Consumer;

public class Foo {
  public void foo() {
    bar(Foo::<caret>accept);
  }

    private static void accept(Void t) {
    }

    public void bar(Consumer<Void> consumer) {
  }
}