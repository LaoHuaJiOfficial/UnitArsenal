package arsenal.content;

import arc.Core;
import arc.scene.Element;
import arc.graphics.Color;
import arc.graphics.g2d.TextureRegion;
import arc.scene.actions.TemporalAction;
import arc.scene.style.TextureRegionDrawable;
import arc.scene.ui.Dialog;
import arc.scene.ui.Button;
import arc.scene.ui.ImageButton;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Table;
import arc.math.Interp;
import arc.math.Mathf;
import arc.struct.IntMap;
import arc.struct.IntSet;
import arc.struct.Seq;
import arc.struct.ObjectMap;
import arc.struct.ObjectSet;
import arc.util.Align;
import arc.util.Scaling;
import arc.util.Strings;
import arc.util.Time;
import arsenal.Refit;
import arsenal.RefitEconomy;
import arsenal.WeaponResearch;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.gen.Unit;
import mindustry.graphics.Pal;
import mindustry.mod.Mods.LoadedMod;
import mindustry.type.ItemStack;
import mindustry.type.UnitType;
import mindustry.type.Weapon;
import mindustry.type.weapons.RepairBeamWeapon;
import mindustry.ui.Styles;
import mindustry.ui.Bar;
import mindustry.ui.dialogs.BaseDialog;

import java.util.Locale;
import java.util.Arrays;

import static mindustry.Vars.*;

public class UnitCustomDialog extends BaseDialog {
    Unit unit;
    boolean mirror = true;
    boolean placing;

    private static final float tileSize = 44f, tilePadding = 2f;
    private static final float headingScale = 1.15f, detailScale = 1.05f;
    private UnitType source;
    private LoadedMod sourceMod;
    private boolean allSources = true;
    private String query = "";
    private int selectedWeapon = -1, columns;
    private boolean narrow, browsing, shortScreen;
    private int mountCount;
    private UnitCustomLayout canvas;
    private final Table library = new Table().top().left();
    private final Table weapons = new Table().top().left();
    private ScrollPane libraryScroll;
    private ScrollPane weaponScroll;
    private Table targetPanel, mountPanel, previewPanel, unitPanel, weaponPanel, footerPanel;
    private final Button.ButtonStyle rowStyle = new Button.ButtonStyle(Styles.flatToggleMenut);
    private final Button.ButtonStyle equipmentStyle = new Button.ButtonStyle(Styles.flatToggleMenut);
    private final ObjectMap<UnitType, Seq<Unit>> groups = new ObjectMap<>();
    private final Seq<UnitType> targetTypes = new Seq<>();
    private final ObjectMap<UnitType, IntMap<Refit.Replacement>> drafts = new ObjectMap<>();
    private final ObjectMap<UnitType, Seq<IntMap<Refit.Replacement>>> draftHistory = new ObjectMap<>();
    private final IntSet selection = new IntSet();
    private final Table mountList = new Table().top();
    private final Table billItems = new Table().left();
    private Seq<Unit> targets;
    private IntMap<Refit.Replacement> edits;
    private Seq<Refit.Replacement> proposal = new Seq<>();
    private Refit.Quote quote;
    private ItemStack[] displayedBill = ItemStack.empty;
    private float quoteDelay;
    private boolean submitting;
    private int openSequence;

    public UnitCustomDialog() {
        super("@arsenal.title");
        setFillParent(false);
        title.setFontScale(headingScale);
        addCloseListener();
        onResize(() -> {
            rebuild();
            pack();
            setOrigin(Align.center);
            setPosition(Core.scene.getWidth() / 2f, Core.scene.getHeight() / 2f, Align.center);
        });
        update(() -> {
            if(!isShown()) return;
            if(unit == null || !state.isGame()) {
                hide();
                return;
            }
            if(!Refit.canTarget(player, unit)) {
                targets.removeAll(target -> !Refit.canTarget(player, target));
                if(targets.isEmpty()) {
                    hide();
                    return;
                } else {
                    unit = targets.first();
                    rebuild();
                }
            }
            if((quoteDelay -= Time.delta) <= 0f) {
                targets.removeAll(target -> !Refit.canTarget(player, target));
                refreshQuote();
                quoteDelay = 12f;
            }
        });
    }

    @Override
    public Dialog show() {
        openSequence++;
        submitting = false;
        groups.clear();
        targetTypes.clear();
        drafts.clear();
        draftHistory.clear();
        for(Unit selected : control.input.selectedUnits) {
            if(!Refit.canTarget(player, selected) || !selectableHull(selected)) continue;
            var group = groups.get(selected.type, () -> {
                targetTypes.add(selected.type);
                return new Seq<>();
            });
            group.addUnique(selected);
        }
        if(targetTypes.isEmpty()) {
            Unit local = player.unit();
            if(!Refit.canTarget(player, local)) return this;
            groups.put(local.type, Seq.with(local));
            targetTypes.add(local.type);
        }
        UnitType localType = player.unit() == null ? null : player.unit().type;
        UnitType hull = localType != null && groups.containsKey(localType) ? localType : targetTypes.first();
        source = isDonor(hull) ? hull : content.units().find(UnitCustomDialog::isDonor);
        sourceMod = source == null ? null : source.minfo.mod;
        allSources = true;
        query = "";
        selectedWeapon = -1;
        browsing = false;
        libraryScroll = weaponScroll = null;
        Seq<Unit> group = groups.get(hull);
        selectTargets(hull, Refit.sandbox() && group.size == 1 && group.first() == player.unit());
        super.show(Core.scene, entrance(this, 0f, -50f, 0.94f, 0f, 0.44f));
        setOrigin(Align.center);
        centerWindow();
        revealPanels();
        return this;
    }

    Weapon candidate() {
        return source == null || selectedWeapon < 0 || selectedWeapon >= source.weapons.size
            ? null : source.weapons.get(selectedWeapon);
    }

    private static boolean selectableHull(Unit unit) {
        for(int i = 0; i < unit.type.weapons.size; i++) if(Refit.isRemovableSlot(unit, i)) return true;
        return unit.mounts.length > unit.type.weapons.size;
    }

    private void selectTargets(UnitType hull, boolean freePlacement) {
        var group = groups.get(hull);
        group.removeAll(target -> !Refit.canTarget(player, target));
        if(group.isEmpty()) return;
        targets = group;
        unit = group.first();
        selection.clear();
        edits = drafts.get(hull, IntMap::new);
        rebuildProposal();
        placing = freePlacement;
        rebuild();
        if(isShown()) {
            pack();
            setOrigin(Align.center);
            setPosition(Core.scene.getWidth() / 2f, Core.scene.getHeight() / 2f, Align.center);
            revealPanels();
        }
    }

    boolean selected(int index) {
        return selection.contains(index);
    }

    Weapon proposedWeapon(int index) {
        Refit.Replacement edit = edits == null ? null : edits.get(index);
        return edit == null ? null : edit.source.weapons.get(edit.weapon);
    }

    String mountLabel(int index) {
        return index < 26 ? String.valueOf((char)('A' + index)) : Integer.toString(index + 1);
    }

    private void rebuildProposal() {
        proposal = new Seq<>(edits.size);
        for(var edit : edits.values()) proposal.add(edit);
        proposal.sort((a, b) -> Integer.compare(a.slot, b.slot));
        if(canvas != null) canvas.invalidateFit();
    }

    private void rebuild() {
        if(unit == null) return;
        float scale = Scl.scl(1f);
        float width = Core.scene.getWidth() / scale - 22f;
        narrow = mobile || width < 880f;
        boolean portrait = narrow && width < 550f;
        float height = Core.scene.getHeight() / scale - 72f;
        shortScreen = narrow && !portrait && height < 485f;
        float catalogWidth = narrow ? width : Mathf.clamp(width * 0.35f, 320f, 740f);
        float libraryWidth = shortScreen ? Mathf.clamp(width * 0.40f, 230f, 390f) : catalogWidth;
        float mountWidth = placing ? 0f : portrait ? width : narrow ? 218f : Mathf.clamp(width * 0.17f, 198f, 310f);
        float editorWidth = portrait ? width : width - mountWidth - (placing ? 0f : 8f)
            - (narrow ? 0f : catalogWidth + 8f);
        columns = Math.max(1, (int)((libraryWidth - 24f) / (tileSize + 2f * tilePadding)));
        float footerHeight = placing || Refit.sandbox() ? 66f : 104f;
        float bodyHeight = Math.max(142f, height - footerHeight - 57f - (narrow && !shortScreen ? 51f : 0f));
        float editorHeight = portrait && !placing ? bodyHeight * 0.52f : bodyHeight;

        float libraryPosition = libraryScroll == null ? 0f : libraryScroll.getScrollY();
        float weaponPosition = weaponScroll == null ? 0f : weaponScroll.getScrollY();
        cont.clear();
        targetPanel = targetBar(width);
        cont.add(targetPanel).width(width).height(51f).padBottom(6f).row();
        if(narrow && !shortScreen) {
            cont.table(this::pageTabs).width(width).padBottom(6f).row();
        }
        mountPanel = previewPanel = unitPanel = weaponPanel = null;
        canvas = null;
        if(narrow && browsing) {
            cont.add(catalog(bodyHeight, libraryWidth)).width(width).height(bodyHeight).row();
        } else {
            cont.table(body -> {
                mountPanel = placing ? null : mountPane();
                previewPanel = editor();
                if(!placing && !portrait) body.add(mountPanel).width(mountWidth).height(bodyHeight).padRight(8f);
                body.add(previewPanel).width(editorWidth).height(editorHeight);
                if(portrait && !placing) {
                    body.row();
                    body.add(mountPanel).width(width).height(bodyHeight - editorHeight - 6f).padTop(6f);
                }
                if(!narrow) body.add(catalog(bodyHeight, libraryWidth)).width(catalogWidth).height(bodyHeight).padLeft(8f);
            }).width(width).row();
        }
        footer(width, narrow);
        if(mountPanel != null) rebuildMounts();
        refreshQuote();
        if(weaponPanel != null) {
            rebuildLibrary();
            rebuildWeapons();
            libraryScroll.setScrollY(libraryPosition);
            weaponScroll.setScrollY(weaponPosition);
        }
    }

    private void pageTabs(Table tabs) {
        tabs.button("@arsenal.preview", Styles.flatTogglet, () -> showPage(false))
            .checked(button -> !browsing).growX().height(45f).padRight(4f).get().getLabel().setFontScale(detailScale);
        tabs.button("@arsenal.weapons", Styles.flatTogglet, () -> showPage(true))
            .checked(button -> browsing).growX().height(45f).get().getLabel().setFontScale(detailScale);
    }

    private void showPage(boolean catalog) {
        if(browsing == catalog) return;
        browsing = catalog;
        rebuild();
        revealPanels();
    }

    private Table targetBar(float width) {
        Table bar = new Table(Tex.pane).margin(3f).left();
        if(!narrow) bar.image(Icon.unitsSmall).size(22f).color(Pal.accent).pad(0f, 6f, 0f, 8f);
        bar.pane(Styles.smallPane, list -> {
            list.left();
            for(UnitType type : targetTypes) {
                var button = new Button(rowStyle);
                button.image(unitIcon(type)).scaling(Scaling.fit).size(27f).pad(0f, 7f, 0f, 8f);
                button.add(type.localizedName).fontScale(headingScale).growX().left().get().setEllipsis(true);
                button.label(() -> " ×" + groups.get(type).size).fontScale(detailScale).right().padRight(7f);
                button.clicked(() -> {
                    if(unit.type != type) selectTargets(type, false);
                });
                button.update(() -> button.setChecked(unit.type == type));
                list.add(button).width(narrow ? 150f : 196f).height(42f).padRight(4f);
            }
        }).scrollY(false).grow();
        if(shortScreen) bar.table(this::pageTabs).width(Math.min(306f, width * 0.43f)).padLeft(6f);
        if(Refit.sandbox() && targets.size == 1 && unit == player.unit()) {
            bar.button(placing ? "@arsenal.replace-mode" : "@arsenal.place-mode", Styles.flatBordert, () -> {
                placing = !placing;
                rebuild();
                revealPanels();
            }).width(Math.min(134f, width * (shortScreen ? 0.23f : 0.42f))).height(42f).padLeft(6f);
        }
        return bar;
    }

    private Table mountPane() {
        Table pane = new Table(Tex.pane).margin(8f).top();
        pane.table(header -> {
            header.image(Icon.wrench).size(18f).color(Pal.accent).pad(0f, 8f, 0f, 8f);
            header.add("@arsenal.mounts").fontScale(headingScale).growX().left();
            header.label(() -> selection.size + " / " + mountCount)
                .color(Pal.accent).right().padRight(8f);
        }).growX().height(32f).padBottom(6f).row();
        pane.table(actions -> {
            actions.button("@arsenal.select-all", Styles.flatBordert, () -> {
                for(int i = 0; i < unit.type.weapons.size; i++) if(Refit.isSlot(unit, i)) selection.add(i);
            }).growX().height(43f).padRight(4f);
            actions.button("@arsenal.deselect", Styles.flatBordert, selection::clear).growX().height(43f).padRight(4f);
            var undo = actions.button(Icon.undo, Styles.defaulti, 18f, this::undoDraft)
                .disabled(button -> draftHistory.get(unit.type) == null || draftHistory.get(unit.type).isEmpty())
                .size(43f).tooltip("@arsenal.undo-draft").get();
            undo.name = "arsenal-undo-draft";
        }).growX().padBottom(6f).row();
        pane.table(actions -> {
            actions.button("@arsenal.strip-originals", Styles.flatBordert, () -> strip(true))
                .disabled(button -> submitting).growX().height(43f).padRight(4f);
            actions.button("@arsenal.strip-all", Styles.flatBordert, () -> strip(false))
                .disabled(button -> submitting).growX().height(43f);
        }).growX().padBottom(6f).row();
        pane.pane(Styles.smallPane, mountList).scrollX(false).grow();
        return pane;
    }

    private void rebuildMounts() {
        mountList.clear();
        mountCount = 0;
        if(placing) return;
        for(int i = 0; i < unit.type.weapons.size; i++) {
            if(!Refit.isSlot(unit, i)) continue;
            mountCount++;
            int index = i;
            Weapon current = unit.mounts[index].weapon;
            Weapon planned = proposedWeapon(index);
            Button row = new Button(equipmentStyle);
            row.add(mountLabel(index)).color(Pal.accent).fontScale(headingScale).width(27f).center().pad(0f, 4f, 0f, 4f);
            boolean empty = Refit.isEmptyMount(current);
            row.table(icon -> {
                if(!empty) icon.add(new WeaponPortrait(current, current.flipSprite)).size(31f);
            }).size(39f).padRight(7f);
            if(planned == null) {
                Weapon anchor = unit.type.weapons.get(index);
                String position = empty ? "@arsenal.empty-mount" : Mathf.zero(anchor.x, 0.01f) ? "@arsenal.center-mount"
                    : anchor.x < 0f ? "@arsenal.left-mount" : "@arsenal.right-mount";
                row.add(position).fontScale(detailScale).minWidth(0f).growX().left().get().setEllipsis(true);
            } else {
                row.image(Icon.rightSmall).size(14f).color(Pal.accent).padRight(6f);
                boolean flipped = Refit.flipsAtSlot(planned, unit.type.weapons.get(index));
                row.add(new WeaponPortrait(planned, flipped)).size(34f);
                row.add().growX();
            }
            row.image(Icon.ok).color(Pal.accent).size(18f).visible(() -> selected(index)).pad(0f, 7f, 0f, 5f);
            row.name = "arsenal-mount-" + index;
            row.clicked(() -> {
                if(!selection.remove(index)) selection.add(index);
            });
            row.update(() -> row.setChecked(selected(index)));
            mountList.add(row).growX().height(51f).padBottom(5f).row();
        }
        if(mountList.getChildren().isEmpty()) mountList.add("@arsenal.no-mounts").wrap().growX().pad(6f);
    }

    private Table editor() {
        Table editor = new Table(Tex.pane).margin(5f);
        canvas = new UnitCustomLayout(this);
        editor.table(Styles.black9, inner -> inner.add(canvas).grow()).grow();
        editor.setClip(true);
        return editor;
    }

    private Table catalog(float height, float libraryWidth) {
        Table catalog = new Table().top();
        unitPanel = new Table(Tex.pane).margin(8f).top();
        unitPanel.table(filter -> {
            filter.label(this::filterName).fontScale(headingScale).growX().left().padLeft(9f).get().setEllipsis(true);
            filter.button(Icon.downOpen, Styles.cleari, 20f, this::showSources).size(44f).tooltip("@arsenal.sources");
        }).growX().height(42f).row();
        unitPanel.table(search -> {
            search.image(Icon.zoomSmall).size(16f).color(Color.lightGray).pad(0f, 8f, 0f, 9f);
            search.field(query, value -> {
                query = value;
                if(libraryScroll != null) {
                    rebuildLibrary();
                    libraryScroll.setScrollYForce(0f);
                }
            }).growX().height(40f).padRight(4f).get().setMessageText(Core.bundle.get("arsenal.search"));
        }).growX().padBottom(5f).row();
        var unitList = unitPanel.pane(Styles.smallPane, library).scrollX(false).growX();
        if(shortScreen) {
            unitList.growY().minHeight(0f);
            catalog.add(unitPanel).width(libraryWidth).growY().padRight(8f);
        } else {
            unitList.height(Mathf.clamp(height * 0.25f, 42f, 180f));
            catalog.add(unitPanel).growX().padBottom(9f).row();
        }
        libraryScroll = unitList.get();

        weaponPanel = new Table(Tex.pane).margin(8f).top();
        weaponPanel.table(Styles.grayPanel, title -> {
            title.image(Icon.layers).size(17f).color(Pal.accent).pad(0f, 8f, 0f, 8f);
            title.label(() -> source == null ? Core.bundle.get("arsenal.weapons") : source.localizedName)
                .fontScale(headingScale).growX().left().get().setEllipsis(true);
        }).growX().height(39f).padBottom(4f).row();
        weaponScroll = weaponPanel.pane(Styles.smallPane, weapons).scrollX(false).grow()
            .minHeight(0f).get();
        catalog.add(weaponPanel).grow();
        return catalog;
    }

    private static boolean isDonor(UnitType type) {
        return !type.isHidden() && type.minfo.error == null && type.weapons.contains(Refit::eligible);
    }

    private boolean matchesFilter(UnitType type) {
        return isDonor(type) && (allSources || type.minfo.mod == sourceMod);
    }

    private String filterName() {
        return allSources ? Core.bundle.get("arsenal.all-sources") : modName(sourceMod);
    }

    private static String modName(LoadedMod mod) {
        if(mod == null) return Core.bundle.get("arsenal.vanilla");
        return mod.meta.displayName == null ? mod.name : mod.meta.displayName;
    }

    private void showSources() {
        BaseDialog picker = new BaseDialog("@arsenal.sources");
        picker.setFillParent(false);
        picker.addCloseButton();
        picker.cont.pane(list -> {
            sourceOption(list, Core.bundle.get("arsenal.all-sources"), null, true, picker);
            sourceOption(list, Core.bundle.get("arsenal.vanilla"), null, false, picker);
            var owners = content.units().select(type -> type.isModded() && isDonor(type)).map(type -> type.minfo.mod);
            var seen = new ObjectSet<LoadedMod>();
            for(LoadedMod mod : owners) {
                if(seen.add(mod)) sourceOption(list, modName(mod), mod, false, picker);
            }
        }).scrollX(false).width(Math.min(344f, Core.scene.getWidth() / Scl.scl(1f) - 36f))
            .maxHeight(Math.min(420f, Core.scene.getHeight() / Scl.scl(1f) * 0.6f));
        showPopup(picker);
    }

    private void sourceOption(Table list, String name, LoadedMod mod, boolean all, BaseDialog picker) {
        list.button(name, Styles.clearTogglet, () -> {
            sourceMod = mod;
            allSources = all;
            if(source == null || !matchesFilter(source)) source = content.units().find(this::matchesFilter);
            selectedWeapon = -1;
            query = "";
            libraryScroll.setScrollYForce(0f);
            rebuild();
            picker.hide();
            reveal(unitPanel, 18f, 0f, 0f);
            reveal(weaponPanel, 18f, 0f, 0.05f);
        }).checked(allSources == all && (all || sourceMod == mod)).growX().height(46f).padBottom(3f).row();
    }

    private void footer(float width, boolean stacked) {
        Table footer = new Table(Tex.pane).margin(7f);
        footerPanel = footer;
        if(!Refit.sandbox()) footer.table(materials -> {
            materials.add("@arsenal.cost").color(Pal.accent).fontScale(headingScale).pad(0f, 4f, 0f, 10f);
            materials.pane(Styles.smallPane, billItems).scrollY(false).growX().height(30f);
        }).growX().padBottom(7f).tooltip("@arsenal.cost-rule").row();
        footer.table(actions -> {
            if(stacked) actions.button(Icon.left, Styles.defaulti, 22f, this::hide).size(48f).tooltip("@back");
            else actions.button("@back", Icon.left, this::hide).size(132f, 48f);
            if(placing) {
                actions.button(Icon.flipX, Styles.squareTogglei, 24f, () -> mirror = !mirror)
                    .checked(button -> mirror).size(48f).padLeft(5f).tooltip("@arsenal.mirror");
                actions.button(Icon.undo, Styles.defaulti, 24f, () -> Refit.requestUndo(unit))
                    .disabled(button -> !Refit.canUndo(unit)).size(48f).padLeft(5f).tooltip("@arsenal.undo");
                actions.button(Icon.trash, Styles.defaulti, 24f, () -> strip(false))
                    .disabled(button -> submitting).size(48f).padLeft(5f).tooltip("@arsenal.strip-all");
            }
            actions.label(this::instructions).wrap().labelAlign(Align.center).color(Color.lightGray)
                .growX().pad(0f, 8f, 0f, 8f).fontScale(detailScale);
            if(!placing) {
                var apply = actions.button(Refit.sandbox() ? "@arsenal.apply" : "@arsenal.install", Icon.hammerSmall, this::install)
                    .disabled(button -> !canInstall()).size(stacked ? 128f : 182f, 48f).get();
                apply.getLabel().setFontScale(headingScale);
                apply.name = "arsenal-install";
            }
        }).growX();
        cont.add(footer).width(width).padTop(8f);
    }

    private void refreshQuote() {
        quote = proposal.isEmpty() ? null : Refit.quote(unit.type, targets, proposal);
        ItemStack[] bill = quote == null ? ItemStack.empty : quote.cost;
        if(Arrays.equals(displayedBill, bill)) return;
        displayedBill = bill;
        billItems.clear();
        for(ItemStack stack : displayedBill) {
            billItems.table(item -> {
                item.left();
                item.image(stack.item.uiIcon).size(20f).padRight(4f);
                item.add(Integer.toString(stack.amount)).fontScale(headingScale);
            }).height(27f).padRight(14f).tooltip(stack.item.localizedName + " " + stack.amount);
        }
    }

    private void updateEdits() {
        rebuildProposal();
        rebuildMounts();
        refreshQuote();
    }

    private void undoDraft() {
        var history = draftHistory.get(unit.type);
        if(history == null || history.isEmpty()) return;
        edits = history.pop();
        drafts.put(unit.type, edits);
        updateEdits();
        reveal(mountList, -1f);
    }

    private void reveal(Table table, float direction) {
        reveal(table, direction * 10f, 0f, 0f);
    }

    private void revealPanels() {
        reveal(targetPanel, 0f, 14f, 0f);
        if(mountPanel != null) reveal(mountPanel, -22f, 0f, 0.04f);
        reveal(previewPanel, 0f, -14f, 0.08f);
        reveal(unitPanel, 22f, 0f, 0.10f);
        reveal(weaponPanel, 22f, 0f, 0.15f);
        reveal(footerPanel, 0f, -22f, 0.19f);
    }

    private static void reveal(Element panel, float x, float y, float delay) {
        if(panel == null) return;
        panel.clearActions();
        panel.addAction(entrance(panel, x, y, 1f, delay, 0.25f));
    }

    private static void showPopup(BaseDialog popup) {
        popup.show(Core.scene, entrance(popup, 0f, -22f, 0.96f, 0f, 0.27f));
        popup.setOrigin(Align.center);
        popup.centerWindow();
    }

    private static TemporalAction entrance(Element element, float x, float y, float scale, float delay, float duration) {
        float startX = Scl.scl(x), startY = Scl.scl(y);
        element.color.a = 0f;
        element.setTranslation(startX, startY);
        element.setScale(scale);
        TemporalAction action = new TemporalAction() {
            @Override
            public boolean act(float delta) {
                return super.act(Math.min(delta, 1f / 30f));
            }

            @Override
            protected void update(float elapsed) {
                float progress = Mathf.clamp((elapsed * getDuration() - delay) / duration);
                float move = Interp.pow3Out.apply(progress);
                element.color.a = Interp.sineOut.apply(progress);
                element.setTranslation(startX * (1f - move), startY * (1f - move));
                element.setScale(Mathf.lerp(scale, 1f, move));
            }
        };
        action.setDuration(delay + duration);
        return action;
    }

    private void rebuildLibrary() {
        library.clear();
        String search = query.trim().toLowerCase(Locale.ROOT);
        Seq<UnitType> matches = new Seq<>();
        Seq<LoadedMod> groups = new Seq<>();
        for(UnitType type : content.units()) {
            if(!matchesFilter(type) || (!search.isEmpty() && !type.name.toLowerCase(Locale.ROOT).contains(search)
                && !type.localizedName.toLowerCase(Locale.ROOT).contains(search))) continue;
            matches.add(type);
            if(!groups.contains(type.minfo.mod, true)) groups.add(type.minfo.mod);
        }
        for(LoadedMod group : groups) {
            library.table(Styles.black6, header -> {
                if(group != null && group.iconTexture != null) header.image(new TextureRegion(group.iconTexture)).size(20f).padRight(7f);
                else header.image(Icon.unitsSmall).size(18f).padRight(7f);
                header.add(modName(group)).color(Pal.accent).fontScale(detailScale).growX().left().get().setEllipsis(true);
            }).growX().height(29f).padBottom(4f).row();
            library.table(grid -> {
                grid.left().top();
                int count = 0;
                for(UnitType type : matches) {
                    if(type.minfo.mod != group) continue;
                    addUnit(grid, type);
                    if(++count % columns == 0) grid.row();
                }
            }).growX().padBottom(7f).row();
        }
        if(matches.isEmpty()) library.add("@arsenal.no-units").color(Color.lightGray).pad(6f);
    }

    private void addUnit(Table table, UnitType type) {
        ImageButton button = tile(table, unitIcon(type), 34f, type.localizedName, () -> {
            source = type;
            selectedWeapon = -1;
            rebuildWeapons();
            reveal(weaponPanel, 16f, 0f, 0f);
            weaponScroll.setScrollYForce(0f);
        });
        button.name = "arsenal-unit-" + type.name;
        button.update(() -> button.setChecked(source == type));
    }

    private static TextureRegion unitIcon(UnitType type) {
        return type.uiIcon != null && type.uiIcon.found() ? type.uiIcon : Icon.units.getRegion();
    }

    private void rebuildWeapons() {
        weapons.clear();
        for(int i = 0; source != null && i < source.weapons.size; i++) {
            UnitType donor = source;
            Weapon weapon = donor.weapons.get(i);
            if(!Refit.eligible(weapon) || (weapon.otherSide >= 0 && weapon.otherSide < i)) continue;
            int index = i;
            boolean compatible = Refit.sandbox() || RefitEconomy.canMount(unit.type, donor, index);
            Button button = new Button(equipmentStyle);

            button.image().color(Pal.accent).width(2f).growY().visible(() -> selectedWeapon == index)
                .pad(7f, 2f, 7f, 0f);
            button.add(new WeaponPortrait(weapon, weapon.flipSprite)).size(45f).pad(4f, 8f, 4f, 7f);
            button.table(text -> {
                text.left();
                float range = weapon.range() / tilesize;
                String category, stats;
                if(weapon instanceof RepairBeamWeapon repair) {
                    category = "arsenal.repair-beam";
                    boolean healsUnits = repair.autoTarget && repair.targetUnits;
                    String targets = healsUnits
                        ? Core.bundle.get(repair.targetBuildings ? "arsenal.repair-allies" : "arsenal.repair-units")
                        : Core.bundle.get("arsenal.repair-buildings");
                    stats = Core.bundle.format("arsenal.repair-stats", Strings.autoFixed(range, 1), targets);
                } else {
                    category = WeaponArt.laser(weapon) ? "arsenal.beam" : "arsenal.projectile";
                    stats = Core.bundle.format("arsenal.weapon-stats", Strings.autoFixed(range, 1),
                        Strings.autoFixed(weapon.reload / 60f, 1));
                }
                text.add(Core.bundle.get(category)).fontScale(headingScale)
                    .minWidth(0f).growX().left().get().setEllipsis(true);
                text.row();
                text.add(stats).color(Color.lightGray).fontScale(detailScale).wrap().growX().left().padTop(3f);
                if(!Refit.sandbox()) {
                    var items = RefitEconomy.installCost(donor, index);
                    text.row();
                    text.table(cost -> {
                        int count = Math.min(narrow ? 2 : 3, items.length);
                        for(int item = 0; item < count; item++) {
                            var stack = items[item];
                            cost.image(stack.item.uiIcon).size(17f).padRight(3f);
                            String amount = stack.amount < 10_000 ? Integer.toString(stack.amount) : mindustry.core.UI.formatAmount(stack.amount);
                            cost.add(amount).fontScale(detailScale).padRight(8f).tooltip(stack.item.localizedName + " " + stack.amount);
                        }
                        if(count < items.length) cost.add("+" + (items.length - count)).fontScale(detailScale).color(Color.lightGray);
                    }).left().padTop(3f);
                }
            }).growX().left().padRight(6f);
            button.table(status -> {
                var glyph = status.image(Icon.lock).size(19f).color(Pal.accent).get();
                status.row();
                status.label(() -> !compatible ? Core.bundle.get("arsenal.hull-too-light-short") : switch(WeaponResearch.status(player.team(), donor, index)) {
                    case unitLocked -> Core.bundle.get("arsenal.research-unit-first");
                    case noRecipe -> Core.bundle.get("arsenal.no-material-recipe-short");
                    case locked -> Core.bundle.get("arsenal.buy");
                    case researching, unlocked -> "";
                }).fontScale(detailScale).color(compatible ? Color.lightGray : Pal.remove).wrap()
                    .labelAlign(Align.center).growX().padTop(3f);
                glyph.update(() -> {
                    var state = WeaponResearch.status(player.team(), donor, index);
                    glyph.setDrawable(!compatible ? Icon.lock : switch(state) {
                        case unitLocked, noRecipe, locked -> Icon.lock;
                        case researching -> Icon.hammerSmall;
                        case unlocked -> Icon.rightOpenSmall;
                    });
                });
            }).width(narrow ? 80f : 98f).padRight(6f);
            button.name = "arsenal-weapon-" + index;
            button.clicked(() -> {
                if(!compatible) {
                    ui.showInfoToast(Core.bundle.get("arsenal.hull-too-light"), 3f);
                    return;
                }
                var status = WeaponResearch.status(player.team(), donor, index);
                if(status == WeaponResearch.Status.locked) {
                    showPurchase(donor, index);
                    return;
                }
                if(status == WeaponResearch.Status.unitLocked || status == WeaponResearch.Status.noRecipe) {
                    ui.showInfoToast(Core.bundle.get(status == WeaponResearch.Status.noRecipe
                        ? "arsenal.no-material-recipe" : "arsenal.unit-locked"), 3f);
                    return;
                }
                if(status == WeaponResearch.Status.researching) return;
                if(!placing && selection.isEmpty()) return;
                selectedWeapon = index;
                if(placing) {
                    if(narrow) showPage(false);
                    return;
                }
                draftHistory.get(unit.type, Seq::new).add(new IntMap<>(edits));
                for(var slots = selection.iterator(); slots.hasNext;) {
                    int slot = slots.next();
                    edits.put(slot, new Refit.Replacement(slot, source, index));
                }
                updateEdits();
                reveal(mountList, -1f);
            });
            weapons.add(button).growX().minHeight(Refit.sandbox() ? 64f : 83f)
                .pad(0f, 3f, 2f, 3f).row();
            boolean researching = compatible && WeaponResearch.status(player.team(), donor, index) == WeaponResearch.Status.researching;
            Bar progress = new Bar(
                () -> Core.bundle.format("arsenal.researching", Mathf.floor(WeaponResearch.progress(player.team(), donor, index) * 100f)),
                () -> Pal.ammo,
                () -> WeaponResearch.progress(player.team(), donor, index)
            );
            Table progressPanel = new Table();
            progressPanel.add(progress).grow();
            progressPanel.visible = researching;
            var progressRow = weapons.add(progressPanel).growX().height(researching ? 24f : 0f)
                .pad(0f, 4f, 5f, 4f);
            progressRow.row();
            button.update(() -> {
                button.setChecked(selectedWeapon == index);
                boolean active = compatible && WeaponResearch.status(player.team(), donor, index) == WeaponResearch.Status.researching;
                if(progressPanel.visible != active) {
                    if(active) {
                        progress.snap();
                        reveal(progressPanel, 0f, -4f, 0f);
                    }
                    progressPanel.visible = active;
                    progressRow.height(active ? 24f : 0f);
                    weapons.invalidateHierarchy();
                }
            });
        }
        if(weapons.getChildren().isEmpty()) weapons.add("@arsenal.no-weapons").color(Color.lightGray).pad(5f);
    }

    private void showPurchase(UnitType donor, int index) {
        BaseDialog dialog = new BaseDialog("@arsenal.buy-weapon");
        dialog.setFillParent(false);
        float width = Math.min(404f, Core.scene.getWidth() / Scl.scl(1f) - 48f);
        Weapon weapon = donor.weapons.get(index);
        dialog.cont.table(Tex.pane, summary -> {
            summary.margin(10f);
            summary.add(new WeaponPortrait(weapon, weapon.flipSprite)).size(50f).padRight(12f);
            summary.table(copy -> {
                copy.add(donor.localizedName).color(Pal.accent).left().row();
                copy.add("@arsenal.team-license").wrap().left().growX();
            }).growX();
        }).width(width).row();
        dialog.cont.add(Core.bundle.format("arsenal.research-time", seconds(RefitEconomy.researchTime(donor, player.team()))))
            .left().pad(10f, 4f, 6f, 4f).row();
        var items = RefitEconomy.researchCost(donor, index);
        int longest = 4;
        for(ItemStack item : items) longest = Math.max(longest, Integer.toString(item.amount).length());
        float costWidth = 76f + (longest - 4) * 12f;
        int costColumns = Math.max(1, (int)(width / (costWidth + 10f)));
        float costHeight = Math.min(128f, Math.max(34f, Mathf.ceil(items.length / (float)costColumns) * 29f + 3f));
        dialog.cont.pane(Styles.smallPane, list -> {
            list.top().left();
            for(int i = 0; i < items.length; i++) {
                ItemStack item = items[i];
                list.table(Styles.black6, cell -> {
                    cell.image(item.item.uiIcon).size(20f).padRight(4f);
                    cell.add(Integer.toString(item.amount));
                }).size(costWidth, 26f).pad(0f, 4f, 3f, 4f).tooltip(item.item.localizedName + " " + item.amount);
                if((i + 1) % costColumns == 0) list.row();
            }
        }).scrollX(false).width(width).height(costHeight).row();
        dialog.buttons.button("@back", Icon.left, dialog::hide).size(Math.min(135f, width / 2f - 6f), 48f);
        var buy = dialog.buttons.button("@arsenal.start-research", Icon.ok, () -> {
            WeaponResearch.request(donor, index);
            dialog.hide();
        }).disabled(button -> WeaponResearch.status(player.team(), donor, index) != WeaponResearch.Status.locked)
            .size(Math.min(183f, width / 2f - 6f), 48f).get();
        buy.name = "arsenal-buy-confirm";
        dialog.addCloseListener();
        showPopup(dialog);
    }

    private static String seconds(float ticks) {
        return Strings.autoFixed(ticks / RefitEconomy.ticksPerSecond, 1);
    }

    private ImageButton tile(Table table, TextureRegion icon, float iconSize, String tip, Runnable clicked) {
        var button = table.button(new TextureRegionDrawable(icon), Styles.squareTogglei, iconSize, clicked)
            .size(tileSize).pad(tilePadding).tooltip(tip).get();
        button.getImage().setScaling(Scaling.fit);
        return button;
    }

    private boolean canInstall() {
        return !submitting && quote != null && quote.mounts > 0
            && (quote.problem == null || (net.client() && quote.problem.equals("arsenal.insufficient")));
    }

    private String instructions() {
        if(placing) return Core.bundle.get(candidate() == null ? "arsenal.sandbox-select" : "arsenal.sandbox-place");
        if(submitting) return Core.bundle.get("arsenal.submitting");
        if(proposal.isEmpty()) return Core.bundle.get(selection.isEmpty() ? "arsenal.select-mount"
            : narrow ? "arsenal.select-weapon-narrow" : "arsenal.select-weapon");
        if(quote == null) return "";
        if(!canInstall()) return Core.bundle.get(quote.problem, "");
        return Refit.sandbox() ? Core.bundle.format("arsenal.batch-summary", quote.units, quote.mounts)
            : Core.bundle.format("arsenal.batch-time", quote.units, quote.mounts, seconds(quote.duration));
    }

    void placeAt(float x, float y) {
        if(placing && candidate() != null) Refit.requestPlacement(unit, source, selectedWeapon, x, y, mirror);
    }

    private void install() {
        if(canInstall()) {
            Refit.requestBatch(unit.type, targets, proposal, submission());
        }
    }

    private void strip(boolean originalsOnly) {
        if(!submitting) Refit.requestStrip(unit.type, targets, originalsOnly, submission());
    }

    private arc.func.Boolc submission() {
        int opening = openSequence;
        submitting = true;
        return accepted -> {
            if(openSequence != opening) return;
            submitting = false;
            if(accepted && isShown()) hide();
        };
    }
}
