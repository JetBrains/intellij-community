package fleet.jmhunit;

import org.openjdk.jmh.infra.Blackhole;

public interface Bench {
  void run(Blackhole blackhole);
}
