import org.jspecify.annotations.NotNull;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
class JSpecifyUnboundedWildcardInNestedTypeArgument<T extends @Nullable Object> {
  final Foo<T> foo = new Foo<>();
  final Bar<@NotNull T> bar1 = get(foo);
  final Bar<@NotNull T> bar2 = JSpecifyUnboundedWildcardInNestedTypeArgument.<T>get(foo);

  {
    accept(new Bar<Pair<String, ?>>() {
    });
    accept(new Bar<Pair<String, ? extends Object>>() {
    });
  }

  static <T extends @Nullable Object> Bar<@NotNull T> get(Foo<T> foo) {
    return new Bar<>() {
    };
  }

  static <A> void accept(Bar<? extends Pair<A, ?>> bar) {
  }

  static class Foo<T extends @Nullable Object> {
  }

  interface Bar<T> {
  }

  interface Pair<A, B> {
  }
}
