package arsenal;

import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Fill;
import arc.graphics.g2d.Lines;
import arc.math.Angles;
import arc.math.Mathf;
import mindustry.entities.Effect;
import mindustry.gen.Unit;
import mindustry.graphics.Layer;
import mindustry.graphics.Pal;

/** Draws the installation progress and completion effects. */
final class RefitEffects {
    private final Effect completion = new Effect(30f, 85f, effect -> {
        Draw.color(Pal.techBlue, Pal.accent, effect.fin());
        float radius = effect.rotation;
        Lines.stroke(1.7f * effect.fout());
        for(int i = 0; i < 4; i++) {
            float angle = 45f + i * 90f;
            Lines.lineAngle(effect.x + Angles.trnsx(angle, radius), effect.y + Angles.trnsy(angle, radius),
                angle, (6f + 12f * effect.fin()) * effect.fout());
        }
        Draw.color(Pal.accent);
        Angles.randLenVectors(effect.id, 9, radius * (0.6f + effect.fin()), (x, y) ->
            Fill.square(effect.x + x, effect.y + y, 1.15f * effect.fout(), 45f));
    });

    void finished(Unit unit) {
        completion.at(unit.x, unit.y, effectRadius(unit));
    }

    float begin() {
        float previousLayer = Draw.z();
        Draw.z(Layer.effect);
        return previousLayer;
    }

    void end(float previousLayer) {
        Draw.reset();
        Draw.z(previousLayer);
    }

    void drawProgress(Unit unit, float progress) {
        float radius = effectRadius(unit);
        float x = unit.x, y = unit.y;
        for(int corner = 0; corner < 4; corner++) {
            int sx = (corner & 1) == 0 ? -1 : 1;
            int sy = (corner & 2) == 0 ? -1 : 1;
            float bx = x + sx * radius, by = y + sy * radius;
            float arm = radius * 0.35f;
            Draw.color(Pal.techBlue, 0.85f);
            Lines.stroke(1.5f);
            Lines.line(bx, by, bx - sx * arm, by);
            Lines.line(bx, by, bx, by - sy * arm);
        }
        float sweep = y + (progress * 2f - 1f) * radius;
        Draw.color(Pal.techBlue, 0.14f);
        Fill.rect(x, sweep, radius * 2f, 4f);
        Draw.color(Pal.accent, 0.9f);
        Lines.stroke(1.1f);
        Lines.line(x - radius, sweep, x + radius, sweep);
        for(int spark = 0; spark < 5; spark++) {
            float phase = (progress * 11f + spark * 0.19f) % 1f;
            float sx = x + Mathf.randomSeed(unit.id + spark * 31, -radius, radius);
            Draw.color(Pal.accent, (1f - phase) * 0.85f);
            Lines.lineAngle(sx + (spark - 2) * phase * 2f, sweep + phase * 6f,
                55f + spark * 17f, (1f - phase) * 4f);
        }
        float rail = y - radius - 5f;
        Draw.color(Pal.gray);
        Fill.rect(x, rail, radius * 2f, 2.8f);
        Draw.color(Pal.accent);
        Fill.rect(x - radius + progress * radius, rail, progress * radius * 2f, 2f);
    }

    private static float effectRadius(Unit unit) {
        return Math.max(8f, unit.hitSize * 0.55f + 3f);
    }
}
