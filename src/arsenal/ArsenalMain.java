package arsenal;

import arc.Events;
import mindustry.game.EventType.ClientLoadEvent;
import mindustry.mod.Mod;

public class ArsenalMain extends Mod {
    public ArsenalMain() {
        Events.on(ClientLoadEvent.class, event -> ArsenalVar.init());
    }

    @Override
    public void loadContent() {
        Refit.loadContent();
    }

    @Override
    public void init() {
        RefitEconomy.init();
        WeaponResearch.init();
        Refit.init();
    }
}
