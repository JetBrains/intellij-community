package p1;

/** See {@link Foo}. */
public class Foo {
    static class Inner {
        p1.Foo outer;
    }

    Foo.Inner inner() {
        return new Foo.Inner();
    }
}
