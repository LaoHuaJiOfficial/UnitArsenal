package arsenal.content;

import arc.scene.ui.Button;
import arc.scene.ui.layout.Table;
import arsenal.ArsenalVar;
import arsenal.Refit;
import mindustry.Vars;
import mindustry.gen.Icon;
import mindustry.gen.Iconc;
import mindustry.ui.Styles;

import static mindustry.Vars.player;

public class Hud {
    public Button arsenalButton;
    public void init(){
        Table minimap = Vars.ui.hudGroup.find("minimap");
        Table table = (Table) minimap.parent;


        arsenalButton = new Button();
        arsenalButton.name = "unit-arsenal-open";
        arsenalButton.table(t -> {
            t.setWidth(table.getWidth());
            t.label(() -> Iconc.settings + " ARSENAL");
        }).expand();
        arsenalButton.visibility = () -> player.unit() != null || Vars.control.input.selectedUnits.any();
        arsenalButton.clicked(() -> ArsenalVar.unitGridDialog.show());

        table.row().add(arsenalButton);
        table.row();
        var cancel = table.button("@arsenal.cancel-install", Icon.undo, Styles.defaultt, Refit::requestCancel)
            .size(146f, 37f).padTop(3f).get();
        cancel.name = "unit-arsenal-cancel";
        cancel.visible(Refit::canCancel);
    }
}
