package arsenal.content;

import arc.Core;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Fill;
import arc.graphics.g2d.Lines;
import arc.graphics.g2d.TextureRegion;
import arc.math.Mathf;
import arc.math.geom.Vec2;
import arc.scene.Element;
import arc.scene.event.ClickListener;
import arc.scene.event.InputEvent;
import arc.scene.ui.layout.Scl;
import arc.struct.FloatSeq;
import arc.struct.IntSeq;
import arc.util.Align;
import arsenal.Refit;
import mindustry.gen.Unit;
import mindustry.entities.units.WeaponMount;
import mindustry.graphics.Pal;
import mindustry.type.UnitType;
import mindustry.type.Weapon;
import mindustry.ui.Fonts;

public class UnitCustomLayout extends Element {
    private final UnitCustomDialog dialog;
    private float centerX, centerY, scale;
    private float fitWidth = -1f, fitHeight;
    private int artRevision;
    private Unit fitted;
    private WeaponMount[] fittedMounts = new WeaponMount[0];
    private final Vec2 pointer = new Vec2();
    private final FloatSeq badges = new FloatSeq();
    private final IntSeq badgeMounts = new IntSeq();

    public UnitCustomLayout(UnitCustomDialog dialog) {
        this.dialog = dialog;
        addListener(new ClickListener() {
            @Override
            public void clicked(InputEvent event, float x, float y) {
                Unit unit = dialog.unit;
                if(unit == null) return;
                fit(unit);
                if(dialog.placing) {
                    if(scale > 0f) dialog.placeAt((x - centerX) / scale, (y - centerY) / scale);
                    return;
                }
                layoutBadges(unit);
                int closest = -1;
                float distance = Mathf.sqr(Scl.scl(22f));
                for(int i = 0; i < badgeMounts.size; i++) {
                    float next = Mathf.dst2(x, y, badges.get(i * 2), badges.get(i * 2 + 1));
                    if(next >= distance) continue;
                    closest = badgeMounts.get(i);
                    distance = next;
                }
                if(closest >= 0) dialog.toggleMount(closest);
            }
        });
    }

    void invalidateFit() {
        fitWidth = -1f;
    }

    private void fit(Unit unit) {
        if(fitted == unit && fitWidth == width && fitHeight == height
            && artRevision == WeaponArt.revision() && java.util.Arrays.equals(fittedMounts, unit.mounts)) return;
        fitted = unit;
        if(fittedMounts.length != unit.mounts.length) fittedMounts = new WeaponMount[unit.mounts.length];
        System.arraycopy(unit.mounts, 0, fittedMounts, 0, fittedMounts.length);
        fitWidth = width;
        fitHeight = height;
        artRevision = WeaponArt.revision();
        TextureRegion hull = hull(unit.type);
        float minX = WeaponArt.hullX(unit.type) - spriteWidth(hull) / 2f;
        float maxX = WeaponArt.hullX(unit.type) + spriteWidth(hull) / 2f;
        float minY = WeaponArt.hullY(unit.type) - spriteHeight(hull) / 2f;
        float maxY = WeaponArt.hullY(unit.type) + spriteHeight(hull) / 2f;
        for(int i = 0; i < unit.mounts.length; i++) {
            if(unit.mounts[i] == null) continue;
            Weapon mount = unit.mounts[i].weapon;
            Weapon candidate = dialog.placing ? null : dialog.proposedWeapon(i);
            boolean replacing = candidate != null && Refit.isSlot(unit, i);
            Weapon weapon = replacing ? candidate : mount;
            if(Refit.isEmptyMount(weapon)) continue;
            // Free placements stay in world coordinates without recentering the underlying chassis.
            if(i >= unit.type.weapons.size) continue;
            Weapon anchor = replacing ? unit.type.weapons.get(i) : mount;
            TextureRegion sprite = WeaponArt.assembly(weapon);
            float halfW = spriteWidth(sprite) / 2f, halfH = spriteHeight(sprite) / 2f;
            boolean flip = replacing ? Refit.flipsAtSlot(weapon, anchor) : weapon.flipSprite;
            float rotation = flip == weapon.flipSprite ? weapon.baseRotation : -weapon.baseRotation;
            float cos = Mathf.cosDeg(rotation), sin = Mathf.sinDeg(rotation);
            float dx = WeaponArt.offsetX(weapon) * (flip ? -1f : 1f), dy = WeaponArt.offsetY(weapon);
            float cx = anchor.x + dx * cos - dy * sin, cy = anchor.y + dx * sin + dy * cos;
            float extX = halfW * Math.abs(cos) + halfH * Math.abs(sin);
            float extY = halfW * Math.abs(sin) + halfH * Math.abs(cos);
            minX = Math.min(minX, cx - extX);
            maxX = Math.max(maxX, cx + extX);
            minY = Math.min(minY, cy - extY);
            maxY = Math.max(maxY, cy + extY);
        }
        float previewWidth = width * 0.77f, previewHeight = height * 0.76f;
        scale = Math.min(Scl.scl(21f), Math.min(previewWidth / Math.max(1f, maxX - minX),
            previewHeight / Math.max(1f, maxY - minY)));
        if(hull != null && hull.scl() * scale >= 3f) scale = Mathf.floor(hull.scl() * scale) / hull.scl();
        centerX = Mathf.round((width - (minX + maxX) * scale) / 2f);
        centerY = Mathf.round((height - (minY + maxY) * scale) / 2f);
    }

    private float mountX(Weapon weapon) {
        return centerX + weapon.x * scale;
    }

    private float mountY(Weapon weapon) {
        return centerY + weapon.y * scale;
    }

    private static TextureRegion hull(UnitType unit) {
        return WeaponArt.hullImage(unit);
    }

    private static float spriteWidth(TextureRegion region) {
        return region == null ? 0f : region.width * region.scl();
    }

    private static float spriteHeight(TextureRegion region) {
        return region == null ? 0f : region.height * region.scl();
    }

    @Override
    public void draw() {
        if(width <= 0f || height <= 0f) return;
        float alpha = parentAlpha * color.a;
        Unit unit = dialog.unit;
        if(unit != null) fit(unit);
        else {
            centerX = width / 2f;
            centerY = height / 2f;
        }

        Draw.color(Pal.gray, 0.28f * alpha);
        float grid = Scl.scl(24f);
        Lines.stroke(1f);
        for(float dx = centerX % grid; dx < width; dx += grid) {
            Lines.line(x + dx, y, x + dx, y + height);
        }
        for(float dy = centerY % grid; dy < height; dy += grid) Lines.line(x, y + dy, x + width, y + dy);

        if(unit != null) {
            Draw.color(Color.white, alpha);
            WeaponArt.drawHullOutline(unit.type, x + centerX, y + centerY, scale);
            drawWeapons(unit, true, alpha);
            Draw.color(Color.white, alpha);
            WeaponArt.drawHull(unit.type, x + centerX, y + centerY, scale);
            drawWeapons(unit, false, alpha);
            if(dialog.placing) drawPlacement(alpha);
            else drawMounts(unit, alpha);
        }
        Draw.reset();
    }

    private void drawWeapons(Unit unit, boolean outlines, float alpha) {
        for(int i = 0; i < unit.mounts.length; i++) {
            if(unit.mounts[i] == null) continue;
            Weapon mount = unit.mounts[i].weapon;
            boolean empty = Refit.isEmptyMount(mount);
            Weapon candidate = dialog.placing ? null : dialog.proposedWeapon(i);
            boolean replacing = candidate != null && Refit.isSlot(unit, i);
            if(empty && !replacing) continue;
            Weapon shown = replacing ? candidate : mount;
            if(outlines && shown.top) continue;
            Weapon anchor = replacing ? unit.type.weapons.get(i) : mount;
            float mx = mountX(anchor), my = mountY(anchor);
            TextureRegion sprite = WeaponArt.assembly(shown);
            if(sprite == null) {
                if(replacing && !outlines) {
                    TextureRegion icon = WeaponArt.icon(shown);
                    float iconScale = Scl.scl(26f) / Math.max(icon.width, icon.height);
                    Draw.color(WeaponArt.color(shown), 0.9f * alpha);
                    Draw.rect(icon, x + mx, y + my, icon.width * iconScale, icon.height * iconScale);
                }
                continue;
            }
            boolean flip = replacing ? Refit.flipsAtSlot(shown, unit.type.weapons.get(i)) : shown.flipSprite;
            float rotation = flip == shown.flipSprite ? shown.baseRotation : -shown.baseRotation;
            Draw.color(Color.white, alpha);
            if(outlines) WeaponArt.drawOutline(shown, x + mx, y + my, scale, rotation, flip);
            else WeaponArt.draw(shown, x + mx, y + my, scale, rotation, flip);
        }
    }

    private void drawPlacement(float alpha) {
        Weapon weapon = dialog.candidate();
        if(weapon == null || !hasMouse() || mindustry.Vars.mobile) return;
        screenToLocalCoordinates(pointer.set(Core.input.mouse()));
        previewAt(weapon, pointer.x, pointer.y, weapon.flipSprite, alpha);
        if(dialog.mirror && Math.abs(pointer.x - centerX) > scale * 0.01f) {
            previewAt(weapon, centerX * 2f - pointer.x, pointer.y, !weapon.flipSprite, alpha);
        }
    }

    private void previewAt(Weapon weapon, float px, float py, boolean flip, float alpha) {
        Draw.color(Color.white, alpha * 0.55f);
        float rotation = flip == weapon.flipSprite ? weapon.baseRotation : -weapon.baseRotation;
        WeaponArt.draw(weapon, x + px, y + py, scale, rotation, flip);
        Draw.color(Pal.accent, alpha);
        Lines.stroke(1f);
        Lines.poly(x + px, y + py, 4, Scl.scl(6f));
    }

    private void layoutBadges(Unit unit) {
        badges.clear();
        badgeMounts.clear();
        float radius = Scl.scl(13f);
        for(int i = 0; i < unit.mounts.length; i++) {
            if(!Refit.isSlot(unit, i)) continue;
            Weapon mount = unit.type.weapons.get(i);
            float cx = mountX(mount), cy = mountY(mount);
            float direction = mount.x < 0f ? -1f : 1f;
            float bx = cx, by = cy;
            for(int step = 0; step < 12; step++) {
                float angle = 48f + ((step + 1) / 2) * (step % 2 == 0 ? 34f : -34f);
                float offset = radius * (step < 8 ? 2.25f : 4.3f);
                bx = Mathf.clamp(cx + direction * Mathf.cosDeg(angle) * offset, radius + 3f, width - radius - 3f);
                by = Mathf.clamp(cy + Mathf.sinDeg(angle) * offset, radius + 3f, height - radius - 3f);
                if(badgeFits(bx, by, radius)) break;
            }
            badges.add(bx, by);
            badgeMounts.add(i);
        }
    }

    private void drawMounts(Unit unit, float alpha) {
        layoutBadges(unit);
        float radius = Scl.scl(13f);
        for(int badge = 0; badge < badgeMounts.size; badge++) {
            int i = badgeMounts.get(badge);
            Weapon mount = unit.type.weapons.get(i);
            float cx = mountX(mount), cy = mountY(mount);
            float bx = badges.get(badge * 2), by = badges.get(badge * 2 + 1);
            boolean selected = dialog.selected(i), planned = dialog.proposedWeapon(i) != null;
            Color tint = selected || planned ? Pal.accent : Color.lightGray;
            Draw.color(Color.black, 0.86f * alpha);
            Lines.stroke(5f);
            Lines.line(x + cx, y + cy, x + bx, y + by);
            Draw.color(tint, alpha);
            Lines.stroke(selected ? 2.5f : 1.5f);
            Lines.line(x + cx, y + cy, x + bx, y + by);
            Fill.circle(x + cx, y + cy, Scl.scl(3.2f));
            Draw.color(Color.black, 0.94f * alpha);
            Fill.circle(x + bx, y + by, radius + 2f);
            Draw.color(tint, alpha);
            Lines.stroke(selected ? 3f : 1.6f);
            Lines.circle(x + bx, y + by, radius);
            if(selected) {
                Draw.color(0.35f, 0.24f, 0.10f, alpha);
                Fill.circle(x + bx, y + by, radius - 2f);
            }
            Fonts.outline.setColor(tint.r, tint.g, tint.b, alpha);
            Fonts.outline.draw(dialog.mountLabel(i), x + bx, y + by + Scl.scl(8f), 0f, Align.center, false);
        }
        Fonts.outline.setColor(Color.white);
    }

    private boolean badgeFits(float x, float y, float radius) {
        for(int i = 0; i < badges.size; i += 2) {
            if(Mathf.within(x, y, badges.get(i), badges.get(i + 1), radius * 2.25f)) return false;
        }
        return true;
    }
}
