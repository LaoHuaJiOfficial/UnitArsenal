package arsenal;

import arsenal.content.Hud;
import arsenal.content.UnitCustomDialog;

public class ArsenalVar {
    public static UnitCustomDialog unitGridDialog;

    public static void init() {
        unitGridDialog = new UnitCustomDialog();
        new Hud().init();
    }
}
