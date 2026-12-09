import lombok.AllArgsConstructor;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;

@NoArgsConstructor
@AllArgsConstructor
public class PublicConstructorLombok {
  private String abcd;
  private int index;

  public <warning descr="Public constructor 'PublicConstructorLombok()'">PublicConstructorLombok</warning>(String abcd) {
    this.abcd = abcd;
  }
}

@RequiredArgsConstructor
class RequiredArgs {
  private final String abcd;
}
