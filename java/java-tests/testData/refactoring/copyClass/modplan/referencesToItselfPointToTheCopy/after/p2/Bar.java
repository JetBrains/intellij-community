package p2;

/** See {@link Bar}. */
public class Bar {
    static class Inner {
        Bar outer;
    }

    Bar.Inner inner() {
        return new Bar.Inner();
    }
}
