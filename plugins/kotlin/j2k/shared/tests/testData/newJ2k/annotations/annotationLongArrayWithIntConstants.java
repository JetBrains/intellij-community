@interface Ann {
    long[] intValues() default {};
}

class J {
    private static final int LEFT = 1;
    private static final int RIGHT = 2;

    void foo() {
        @Ann(intValues = {1, 2})
        int x;

        @Ann(intValues = {LEFT, RIGHT})
        int y;
    }
}
