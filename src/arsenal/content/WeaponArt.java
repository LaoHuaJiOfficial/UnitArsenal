package arsenal.content;

import arc.Core;
import arc.Events;
import arc.graphics.Color;
import arc.graphics.Pixmap;
import arc.graphics.Texture;
import arc.graphics.Texture.TextureFilter;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.TextureRegion;
import arc.graphics.gl.FrameBuffer;
import arc.math.Angles;
import arc.math.Mat;
import arc.math.Mathf;
import arc.struct.ObjectMap;
import arc.struct.ObjectSet;
import arc.struct.Seq;
import arc.util.Log;
import arc.util.ScreenUtils;
import mindustry.entities.bullet.BasicBulletType;
import mindustry.entities.bullet.ContinuousBulletType;
import mindustry.entities.bullet.LaserBulletType;
import mindustry.entities.bullet.PointLaserBulletType;
import mindustry.entities.part.DrawPart;
import mindustry.entities.part.EffectSpawnerPart;
import mindustry.entities.part.HaloPart;
import mindustry.entities.part.RegionPart;
import mindustry.entities.part.ShapePart;
import mindustry.game.EventType;
import mindustry.gen.Icon;
import mindustry.graphics.Pal;
import mindustry.type.Weapon;
import mindustry.type.weapons.RepairBeamWeapon;
import mindustry.type.UnitType;

final class WeaponArt {
    private static final ObjectMap<Weapon, Picture> pictures = new ObjectMap<>();
    private static final ObjectMap<UnitType, Weapon> hulls = new ObjectMap<>();
    private static final ObjectMap<Weapon, Weapon> outlines = new ObjectMap<>();
    private static final ObjectSet<Weapon> requested = new ObjectSet<>();
    private static final Seq<Weapon> queue = new Seq<>();
    private static final DrawPart.PartParams params = new DrawPart.PartParams();
    private static FrameBuffer buffer;
    private static int revision;

    static {
        Events.run(EventType.Trigger.uiDrawBegin, WeaponArt::prepare);
        Events.on(EventType.DisposeEvent.class, event -> {
            for(Picture picture : pictures.values()) picture.region.texture.dispose();
            if(buffer != null) buffer.dispose();
        });
    }

    private WeaponArt() {}

    static final class Picture {
        final TextureRegion region;
        final float x, y;

        Picture(TextureRegion region, float x, float y) {
            this.region = region;
            this.x = x;
            this.y = y;
        }
    }

    static TextureRegion sprite(Weapon weapon) {
        return weapon.region != null && weapon.region.found() ? weapon.region : null;
    }

    private static Weapon hull(UnitType type) {
        return hulls.get(type, () -> {
            Weapon visual = new Weapon();
            visual.region = type.region != null && type.region.found() ? type.region : type.fullIcon;
            visual.outlineRegion = type.outlineRegion;
            visual.cellRegion = type.cellRegion;
            visual.parts = type.parts;
            visual.top = false;
            return visual;
        });
    }

    static TextureRegion hullImage(UnitType type) {
        return assembly(hull(type));
    }

    static float hullX(UnitType type) {
        return offsetX(hull(type));
    }

    static float hullY(UnitType type) {
        return offsetY(hull(type));
    }

    static void drawHull(UnitType type, float x, float y, float scale) {
        draw(hull(type), x, y, scale, 0f, false);
    }

    static void drawHullOutline(UnitType type, float x, float y, float scale) {
        drawOutline(hull(type), x, y, scale, 0f, false);
    }

    static void drawOutline(Weapon weapon, float x, float y, float scale, float rotation, boolean flip) {
        if(!found(weapon.outlineRegion)) return;
        var outline = outlines.get(weapon, () -> {
            var visual = new Weapon();
            visual.region = weapon.outlineRegion;
            return visual;
        });
        draw(outline, x, y, scale, rotation, flip);
    }

    private static Picture picture(Weapon weapon) {
        if(weapon.parts.isEmpty() && !found(weapon.cellRegion) && (!weapon.top || !found(weapon.outlineRegion))) return null;
        if(requested.add(weapon)) queue.add(weapon);
        return pictures.get(weapon);
    }

    static int revision() {
        return revision;
    }

    static TextureRegion assembly(Weapon weapon) {
        Picture picture = picture(weapon);
        return picture == null ? sprite(weapon) : picture.region;
    }

    static float offsetX(Weapon weapon) {
        Picture picture = picture(weapon);
        return picture == null ? 0f : picture.x;
    }

    static float offsetY(Weapon weapon) {
        Picture picture = picture(weapon);
        return picture == null ? 0f : picture.y;
    }

    static void draw(Weapon weapon, float x, float y, float scale, float rotation, boolean flip) {
        TextureRegion region = assembly(weapon);
        if(region == null) return;
        float dx = offsetX(weapon) * (flip ? -1f : 1f), dy = offsetY(weapon);
        Draw.rect(region, x + Angles.trnsx(rotation, dx, dy) * scale, y + Angles.trnsy(rotation, dx, dy) * scale,
            region.width * region.scl() * scale * (flip ? -1f : 1f), region.height * region.scl() * scale, rotation);
    }

    static TextureRegion icon(Weapon weapon) {
        TextureRegion composite = assembly(weapon);
        if(composite != null) return composite;
        if(laser(weapon)) return Icon.waves.getRegion();
        if(weapon.bullet instanceof BasicBulletType bullet && bullet.frontRegion != null && bullet.frontRegion.found()) {
            return bullet.frontRegion;
        }
        return Icon.turret.getRegion();
    }

    static Color color(Weapon weapon) {
        if(assembly(weapon) != null) return Color.white;
        if(weapon instanceof RepairBeamWeapon repair) return repair.laserColor;
        if(weapon.bullet instanceof LaserBulletType laser && laser.colors.length > 0) return laser.colors[0].cpy().a(1f);
        if(weapon.bullet instanceof BasicBulletType bullet) return bullet.frontColor;
        return Pal.accent;
    }

    static boolean laser(Weapon weapon) {
        return weapon instanceof RepairBeamWeapon || weapon.bullet instanceof LaserBulletType || weapon.bullet instanceof ContinuousBulletType
            || weapon.bullet instanceof PointLaserBulletType;
    }

    private static void prepare() {
        if(queue.isEmpty()) return;
        // Work outside the scene's clipped draw pass, and spread texture uploads across frames.
        var filters = new Seq<TextureState>();
        Draw.flush();
        try {
            for(Texture texture : Core.atlas.getTextures()) {
                if(texture.getMinFilter() == TextureFilter.nearest && texture.getMagFilter() == TextureFilter.nearest) continue;
                filters.add(new TextureState(texture));
                texture.setFilter(TextureFilter.nearest);
            }
            int budget = mindustry.Vars.mobile ? 2 : 4;
            for(int i = 0; i < budget && !queue.isEmpty(); i++) {
                Weapon weapon = queue.remove(0);
                try {
                    Picture picture = render(weapon);
                    if(picture != null) {
                        pictures.put(weapon, picture);
                        revision++;
                    }
                } catch(RuntimeException | LinkageError error) {
                    Log.warn("Unit Arsenal could not assemble preview for @: @", weapon.name, error.toString());
                }
            }
        } finally {
            for(TextureState filter : filters) filter.texture.setFilter(filter.min, filter.mag);
        }
    }

    private static Picture render(Weapon weapon) {
        float radius = Math.max(12f, sprite(weapon) == null ? 12f
            : Mathf.len(weapon.region.width, weapon.region.height) * weapon.region.scl() / 2f);
        for(DrawPart part : weapon.parts) radius = Math.max(radius, extent(part));
        radius = Math.min(256f, radius + 8f);
        float pixelsPerUnit = Math.min(sprite(weapon) == null ? 4f : 1f / sprite(weapon).scl(), 1024f / (radius * 2f));
        int size = Math.max(32, Mathf.ceil(radius * pixelsPerUnit) * 2);
        radius = size / (2f * pixelsPerUnit);
        if(buffer == null) buffer = new FrameBuffer(size, size);
        else buffer.resize(size, size);

        Mat projection = new Mat(Draw.proj()), transform = new Mat(Draw.trans());
        float z = Draw.z(), xscl = Draw.xscl, yscl = Draw.yscl, pixelScale = Draw.scl;
        float color = Draw.getColorPacked(), mix = Draw.getMixColorPacked();
        var shader = Draw.getShader();
        var blend = Draw.getBlend();
        Pixmap pixels;
        Draw.flush();
        buffer.begin(Color.clear);
        try {
            Draw.proj(-radius, -radius, radius * 2f, radius * 2f);
            Draw.trans(new Mat());
            Draw.shader();
            Draw.reset();
            Draw.xscl = Draw.yscl = 1f;
            Draw.sort(true);
            Draw.z(20f);
            params.set(1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 90f);
            for(DrawPart part : weapon.parts) if(part.under) drawPart(part, params);
            Draw.z(20f);
            if(weapon.top) drawRegion(weapon.outlineRegion);
            drawRegion(sprite(weapon));
            Draw.color(Pal.accent);
            drawRegion(weapon.cellRegion);
            Draw.color();
            for(DrawPart part : weapon.parts) if(!part.under) drawPart(part, params);
            Draw.flush();
            pixels = ScreenUtils.getFrameBufferPixmap(0, 0, size, size, true);
        } finally {
            Draw.flush();
            Draw.sort(false);
            buffer.end();
            Draw.proj(projection);
            Draw.trans(transform);
            Draw.shader(shader);
            Draw.blend(blend);
            Draw.scl(xscl, yscl);
            Draw.scl = pixelScale;
            Draw.color(color);
            Draw.mixcol(mix);
            Draw.z(z);
        }

        try {
            int left = size, right = -1, top = size, bottom = -1;
            for(int y = 0; y < size; y++) {
                for(int x = 0; x < size; x++) {
                    if(pixels.getA(x, y) >= 16) {
                        left = Math.min(left, x);
                        right = Math.max(right, x);
                        top = Math.min(top, y);
                        bottom = Math.max(bottom, y);
                    }
                }
            }
            if(right < left) return null;
            int border = 1;
            left = Math.max(0, left - border);
            right = Math.min(size - 1, right + border);
            top = Math.max(0, top - border);
            bottom = Math.min(size - 1, bottom + border);
            Pixmap cropped = pixels.crop(left, top, right - left + 1, bottom - top + 1);
            try {
                Texture texture = new Texture(cropped);
                texture.setFilter(TextureFilter.nearest);
                TextureRegion region = new TextureRegion(texture);
                region.scale = 1f / (pixelsPerUnit * pixelScale);
                return new Picture(region, ((left + right + 1f) / 2f - size / 2f) / pixelsPerUnit,
                    (size / 2f - (top + bottom + 1f) / 2f) / pixelsPerUnit);
            } finally {
                cropped.dispose();
            }
        } finally {
            pixels.dispose();
        }
    }

    private static void drawRegion(TextureRegion region) {
        if(found(region)) Draw.rect(region, 0f, 0f);
    }

    private static boolean found(TextureRegion region) {
        return region != null && region.found();
    }

    private static boolean included(DrawPart part) {
        return !(part instanceof ShapePart || part instanceof HaloPart || part instanceof EffectSpawnerPart);
    }

    private static void drawPart(DrawPart part, DrawPart.PartParams params) {
        if(!included(part)) return;
        Seq<RegionState> restore = new Seq<>();
        filter(part, restore);
        try {
            part.draw(params);
        } finally {
            for(RegionState state : restore) {
                state.part.children = state.children;
                state.part.outlines = state.outlines;
            }
        }
    }

    private static void filter(DrawPart part, Seq<RegionState> restore) {
        if(!(part instanceof RegionPart region)) return;
        restore.add(new RegionState(region, region.children, region.outlines));
        region.children = region.children.select(WeaponArt::included);
        if(region.drawRegion && region.regions.length > 0) {
            region.outlines = new TextureRegion[region.regions.length];
            RegionState state = restore.peek();
            var empty = new TextureRegion(Core.atlas.white());
            empty.width = empty.height = 0;
            for(int i = 0; i < region.outlines.length; i++) {
                region.outlines[i] = i < state.outlines.length && found(state.outlines[i])
                    ? state.outlines[i] : empty;
            }
        }
        for(DrawPart child : region.children) filter(child, restore);
    }

    private static float extent(DrawPart part) {
        if(!included(part)) return 0f;
        if(part instanceof RegionPart region) {
            float radius = 0f;
            for(TextureRegion sprite : region.regions) {
                if(sprite != null && sprite.found()) {
                    radius = Math.max(radius, Mathf.len(sprite.width, sprite.height) * sprite.scl() / 2f
                        * Math.max(Math.abs(region.xScl) + Math.abs(region.growX), Math.abs(region.yScl) + Math.abs(region.growY)));
                }
            }
            for(DrawPart child : region.children) radius = Math.max(radius, extent(child));
            float move = Mathf.len(region.moveX, region.moveY);
            for(var change : region.moves) move += Mathf.len(change.x, change.y);
            return radius + Mathf.len(region.x, region.y) + move + Mathf.len(region.originX, region.originY);
        }
        return 64f;
    }

    private static class RegionState {
        final RegionPart part;
        final Seq<DrawPart> children;
        final TextureRegion[] outlines;

        RegionState(RegionPart part, Seq<DrawPart> children, TextureRegion[] outlines) {
            this.part = part;
            this.children = children;
            this.outlines = outlines;
        }
    }

    private static class TextureState {
        final Texture texture;
        final TextureFilter min, mag;

        TextureState(Texture texture) {
            this.texture = texture;
            min = texture.getMinFilter();
            mag = texture.getMagFilter();
        }
    }
}
