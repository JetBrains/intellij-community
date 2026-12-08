// "Introduce variable and surround with 'if (string != null)'" "true-preview"
import org.jetbrains.annotations.Nullable;
import java.util.function.IntSupplier;

class A {
    native @Nullable String getString();

    void test() {
        IntSupplier sup = () -> getString().len<caret>gth();
    }
}
