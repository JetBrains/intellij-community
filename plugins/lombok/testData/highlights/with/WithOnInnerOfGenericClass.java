import lombok.AllArgsConstructor;
import lombok.With;

public class WithOnInnerOfGenericClass<T> {
  @With
  @AllArgsConstructor
  public class Inner {
    private T value;

    public T get() {
      return value;
    }
  }

  public static String use(WithOnInnerOfGenericClass<String>.Inner inner) {
    return inner.withValue("text").get();
  }
}
