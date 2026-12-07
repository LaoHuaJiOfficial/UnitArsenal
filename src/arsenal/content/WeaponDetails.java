package arsenal.content;

import arc.Core;
import arc.func.Boolp;
import arc.graphics.Color;
import arc.scene.ui.layout.Table;
import arsenal.RefitEconomy;
import arsenal.WeaponResearch;
import arsenal.WeaponResearch.Status;
import mindustry.gen.Icon;
import mindustry.graphics.Pal;
import mindustry.type.ItemStack;
import mindustry.type.UnitType;
import mindustry.ui.Bar;
import mindustry.ui.Styles;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

import static mindustry.Vars.player;

final class WeaponDetails extends Table {
    private final UnitType hull, donor;
    private final int weapon;
    private final boolean compatible;
    private final Boolp noMountSelected;
    private final Runnable stage;
    private Status shownStatus;
    private CoreBuild core;

    WeaponDetails(UnitType hull, UnitType donor, int weapon, boolean compatible, Boolp noMountSelected, Runnable stage) {
        super(Styles.grayPanel);
        this.hull = hull;
        this.donor = donor;
        this.weapon = weapon;
        this.compatible = compatible;
        this.noMountSelected = noMountSelected;
        this.stage = stage;
        name = "arsenal-weapon-details";
        margin(10f);
        left().top();
        refresh();
        update(this::refresh);
    }

    private void refresh() {
        core = WeaponResearch.paymentCore(player);
        Status status = status();
        if(status == shownStatus) return;
        shownStatus = status;
        clearChildren();

        ItemStack[] research = status == Status.locked ? RefitEconomy.researchCost(donor, weapon) : ItemStack.empty;
        ItemStack[] install = compatible && status != Status.noRecipe
            ? RefitEconomy.installCost(donor, weapon) : ItemStack.empty;

        switch(status) {
            case unitLocked -> message("@arsenal.unit-locked");
            case noRecipe -> message("@arsenal.no-material-recipe");
            case locked -> label(() -> Core.bundle.format("arsenal.research-time", UnitCustomDialog.seconds(
                RefitEconomy.researchTime(donor, player.team())))).color(Pal.accent).wrap().growX().left().padBottom(3f).row();
            case researching -> {
                label(() -> Core.bundle.format("arsenal.research-remaining",
                    UnitCustomDialog.seconds(WeaponResearch.remaining(player.team(), donor, weapon))))
                    .left().padBottom(4f).row();
                add(new Bar(
                    () -> Core.bundle.format("arsenal.researching", (int)(WeaponResearch.progress(player.team(), donor, weapon) * 100f)),
                    () -> Pal.ammo,
                    () -> WeaponResearch.progress(player.team(), donor, weapon)
                )).growX().height(24f).padBottom(8f).row();
            }
            case unlocked -> add("@arsenal.researched").color(Pal.accent).left().padBottom(6f).row();
        }
        if(install.length > 0) {
            label(() -> Core.bundle.format("arsenal.mount-install-time", UnitCustomDialog.seconds(
                RefitEconomy.singleInstallTime(hull, donor, weapon, player.team()))))
                .color(Color.lightGray).wrap().growX().left().padBottom(4f).row();
        }
        if(research.length > 0 || install.length > 0) {
            table(Styles.grayPanelDark, quote -> materials(quote, research, install))
                .growX().minWidth(0f).padTop(3f).row();
        }
        if(status == Status.locked) {
            button("@arsenal.start-research", Icon.ok, Styles.flatBordert, () -> WeaponResearch.request(donor, weapon))
                .disabled(button -> status() != Status.locked || core == null || !core.items.has(research))
                .growX().minWidth(0f).height(43f).padTop(8f).get().name = "arsenal-start-research";
            row();
        }
        if(!compatible) {
            message("@arsenal.hull-too-light");
        } else if(status == Status.unlocked) {
            button("@arsenal.stage-weapon", Icon.right, Styles.flatBordert, stage).disabled(button -> noMountSelected.get())
                .growX().minWidth(0f).height(43f).padTop(8f).get().name = "arsenal-stage-weapon";
        }
    }

    private void materials(Table quote, ItemStack[] research, ItemStack[] install) {
        boolean showResearch = research.length > 0, showInstall = install.length > 0;
        quote.margin(6f, 8f, 6f, 8f);
        quote.defaults().padLeft(8f).right();
        quote.add("@arsenal.quote-material").color(Color.lightGray).growX().left().padLeft(0f).padBottom(4f);
        if(showResearch) quote.add("@arsenal.quote-research").color(Pal.accent).padBottom(4f);
        if(showInstall) quote.add("@arsenal.quote-install").color(Color.lightGray).padBottom(4f);
        if(showResearch) quote.add("@arsenal.quote-short").color(Color.lightGray).padBottom(4f);
        quote.row();

        // Both quotes use the donor's production materials in the same order.
        ItemStack[] materials = showResearch ? research : install;
        for(int i = 0; i < materials.length; i++) {
            ItemStack stack = materials[i];
            quote.table(material -> {
                material.image(stack.item.uiIcon).size(20f).padRight(6f);
                material.add(stack.item.localizedName).minWidth(0f).growX().left().get().setEllipsis(true);
            }).minWidth(26f).growX().height(26f).padLeft(0f).tooltip(stack.item.localizedName);
            if(showResearch) quote.add(Integer.toString(research[i].amount));
            if(showInstall) quote.add(Integer.toString(install[i].amount));
            if(showResearch) {
                var shortage = quote.add("—").name("arsenal-short-" + stack.item.name).get();
                shortage.update(() -> {
                    int missing = Math.max(0, stack.amount - (core == null ? 0 : core.items.get(stack.item)));
                    shortage.setText(missing == 0 ? "—" : Integer.toString(missing));
                    shortage.setColor(missing == 0 ? Color.gray : Pal.remove);
                });
            }
            quote.row();
        }
    }

    private void message(String key) {
        add(key).color(Pal.remove).wrap().growX().minWidth(0f).left().padTop(4f).padBottom(4f).row();
    }

    private Status status() {
        return WeaponResearch.status(player.team(), donor, weapon);
    }
}
