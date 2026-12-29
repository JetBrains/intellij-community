import javax.swing.*;

public class EnumComponent extends JPanel {
  public enum Choice {SAFE, OTHER}

  private Choice choice = Choice.SAFE;

  public Choice getChoice() {
    return choice;
  }

  public void setChoice(Choice choice) {
    this.choice = choice;
  }
}
