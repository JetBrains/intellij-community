import java.util.function.Supplier;

public class Test {
    static <T> T compute(Supplier<T> supplier) {
        return supplier.get();
    }

    String area(boolean gutter) {
        return compute(() -> {
            if (gutter) {
                return "gutter";
            }
            return "editor";
        });
    }
}
