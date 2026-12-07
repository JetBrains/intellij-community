package fleet.jmhunit;

import org.openjdk.jmh.runner.options.ChainedOptionsBuilder;

public interface Prepare {
  Bench prepare(ChainedOptionsBuilder options);
}