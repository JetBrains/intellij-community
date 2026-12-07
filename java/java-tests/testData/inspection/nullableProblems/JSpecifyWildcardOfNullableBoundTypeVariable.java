import java.util.function.Supplier;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
class JSpecifyWildcardOfNullableBoundTypeVariable {
  interface MySupplier<T extends @Nullable Object> {
  }

  static class MyThing<T extends @Nullable Object> {
    private final MySupplier<? extends T> customSupplier;
    private final Supplier<? extends T> supplier;

    MyThing(MySupplier<? extends T> customSupplier, Supplier<? extends T> supplier) {
      this.customSupplier = customSupplier;
      this.supplier = supplier;
    }

    void assign(MySupplier<? extends T> extendsT, MySupplier<T> exactT, MySupplier<? super T> superT) {
      MySupplier<? extends T> a = extendsT;
      MySupplier<? extends T> b = exactT;
      MySupplier<? super T> c = superT;
      MySupplier<? super T> d = exactT;
    }
  }
}
