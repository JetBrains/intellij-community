// "Introduce variable and surround with 'if (string != null)'" "true-preview"
import org.jetbrains.annotations.Nullable;

class A {
    native @Nullable String getString();

    int test(int k) {
        return switch (k) {
            case 1 -> getString().len<caret>gth();
            default -> 0;
        };
    }
}
