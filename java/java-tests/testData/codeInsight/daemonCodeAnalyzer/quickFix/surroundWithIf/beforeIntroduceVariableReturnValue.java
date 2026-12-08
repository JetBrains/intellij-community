// "Introduce variable and surround with 'if (string != null)'" "true-preview"
import org.jetbrains.annotations.Nullable;

class A {
    native @Nullable String getString();

    int test() {
        return getString().len<caret>gth();
    }
}
