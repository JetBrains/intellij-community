import java.util.ArrayList;

public class J {
    void foo(ArrayList<Integer> numbers) {
        numbers.forEach((n) -> n = n + 1);
        numbers.forEach((n) -> {
            n = n + 1;
        });
    }

    public String removeRedundantType() {
        LambdaApi api = new LambdaApi();
        return api.apply((String value) -> api.describe(value));
    }

    public String preserveOverload() {
        LambdaApi api = new LambdaApi();
        return api.apply((CharSequence value) -> api.describe(value));
    }

    public String preserveGenericLambda() {
        LambdaApi api = new LambdaApi();
        return api.generic((String value) -> api.describe(value));
    }
}
