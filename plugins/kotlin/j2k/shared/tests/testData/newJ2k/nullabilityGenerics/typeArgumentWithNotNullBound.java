import test.ExtensionPoint;
import test.Overrider;

public class Test {
    private final ExtensionPoint<Overrider> point = new ExtensionPoint<>();

    String actionId() {
        String id = point.computeSafeIfAny(overrider -> overrider.actionId());
        return id != null ? id : "default";
    }
}
