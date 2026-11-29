package testing;

public class Bean implements HasCount {
    private int count;
    @Override public int getHit() { return count; }
    public void setHit(int count) { this.count = count; }
}