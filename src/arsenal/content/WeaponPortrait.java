package arsenal.content;

import arc.graphics.g2d.Draw;
import arc.graphics.g2d.TextureRegion;
import arc.scene.Element;
import mindustry.type.Weapon;

final class WeaponPortrait extends Element {
    private final Weapon weapon;
    private final boolean mirrored;

    WeaponPortrait(Weapon weapon, boolean mirrored) {
        this.weapon = weapon;
        this.mirrored = mirrored;
    }

    @Override
    public void draw() {
        TextureRegion region = WeaponArt.icon(weapon);
        float scale = Math.min(width / Math.max(1f, region.width), height / Math.max(1f, region.height));
        Draw.color(WeaponArt.color(weapon), parentAlpha * color.a);
        Draw.rect(region, x + width / 2f, y + height / 2f, region.width * scale * (mirrored ? -1f : 1f),
            region.height * scale);
        Draw.reset();
    }
}
