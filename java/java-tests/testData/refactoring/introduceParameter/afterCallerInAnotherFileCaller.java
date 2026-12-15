public class Caller {
    int use(Provider p) {
        return p.calc(5, Math.max(1, 2));
    }
}
