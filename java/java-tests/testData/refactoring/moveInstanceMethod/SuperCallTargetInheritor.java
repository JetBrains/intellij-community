public class OriginalClass {
    public int m() {
        return 1;
    }
    public class C extends OriginalClass {
        public int <caret>m(B b) {
            return super.m();
        }
    }
}
class B extends OriginalClass {
}
