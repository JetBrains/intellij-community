package inspection.defaultConstructor;

import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.SuperBuilder;

public class DataWithSuperBuilderParentClass {
  public static void main(String[] args) {
    System.out.println(SuperBuilderChild.builder().build());
  }
}

@Data
@SuperBuilder
abstract class SuperBuilderParent {
}

@Data
@SuperBuilder
@EqualsAndHashCode(callSuper = true)
class SuperBuilderChild extends SuperBuilderParent {
}
