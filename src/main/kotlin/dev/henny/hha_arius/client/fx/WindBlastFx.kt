package dev.henny.hha_arius.client.fx

import dev.henny.hha.client.vfx.VfxDraw
import dev.henny.hha.client.vfx.VfxLayers
import dev.henny.hha.client.vfx.withAlpha
import net.minecraft.client.render.RenderLayer
import net.minecraft.client.util.math.MatrixStack
import net.minecraft.client.world.ClientWorld
import net.minecraft.entity.Entity
import net.minecraft.particle.ParticleTypes
import net.minecraft.util.math.Vec3d
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Windstoß aus Solvanes Klinge, mit dem Arius alle Spieler gemeinsam aus dem Tempel wirft (seit 1.15.16 statt des Tritts;
 * Spieler: „er kann nicht mit einem Tritt vier Leute treffen, lieber ein Windstoß, der uns wegschleudert“).
 * Über [dev.henny.hha_arius.net.FxKind.GALE] mit `b >= 1`:
 * - `mode == 1` **Sammeln** (`origin` = Arius' Füße, `dir` = Stoßrichtung, [arg] = Radius, [owner] = Arius): Schnee und
 *   breite Frostbänder ziehen spiralig von allen Seiten in die tief zurückgenommene Klinge, ein weicher Ring am Boden
 *   zieht sich um seine Füße zusammen.
 * - `mode == 2` **Stoß** (`origin` = Abgang vor der Klinge, `dir` = Richtung × Reichweite, [arg] = Blöcke pro Tick):
 *   eine breite, nach vorn gewölbte Frostwind-Wand rollt den Mittelgang hinunter, wird dabei breiter und höher (füllt den
 *   Gang, erfasst also jeden, der dort steht), zieht weiche Windbahnen und Schneestaub hinter sich her und läuft hinter
 *   dem Tor sauber aus. Eisweiß und Eisblau mit einem leichten Marinesaum an der Vorderkante, damit sie auch vor Schnee
 *   lesbar bleibt.
 */
class WindBlastFx(
    private val origin: Vec3d,
    dir: Vec3d,
    private val arg: Float,
    private val mode: Int,
    private val owner: Entity?,
    life: Int,
) : AriusFx(life) {
    private val flat = Vec3d(dir.x, 0.0, dir.z)
    private val reach = flat.length().coerceAtLeast(1.0)
    private val fwd = if (flat.lengthSquared() < 1e-6) Vec3d(0.0, 0.0, 1.0) else flat.normalize()
    private val side = Vec3d(-fwd.z, 0.0, fwd.x)

    override val persistent: Boolean get() = true

    private class Stream(val angle: Double, val radius: Double, val height: Double, val spin: Double, val delay: Float, val width: Double, val bright: Boolean)

    private val streams: List<Stream> = if (mode == 1) {
        val r = kotlin.random.Random(origin.hashCode())
        List(12) { i ->
            Stream(
                angle = i * (2 * PI / 12) + r.nextDouble() * 0.4,
                radius = arg * (0.75 + r.nextDouble() * 0.4),
                height = 0.4 + r.nextDouble() * 3.4,
                spin = (if (i % 2 == 0) 1.0 else -1.0) * (1.4 + r.nextDouble() * 0.9),
                delay = (i % 6) * 2.2f + r.nextFloat() * 1.5f,
                width = 0.22 + r.nextDouble() * 0.16,
                bright = i % 3 != 0,
            )
        }
    } else emptyList()

    private class Streak(val across: Double, val height: Double, val lag: Double, val len: Double, val half: Double, val speed: Float, val blue: Boolean)

    private val streaks: List<Streak> = if (mode == 2) {
        val r = kotlin.random.Random(origin.hashCode() xor 0x5EED)
        List(18) { i ->
            Streak(
                across = (i / 17.0) * 2.0 - 1.0 + (r.nextDouble() - 0.5) * 0.08,
                height = 0.12 + r.nextDouble() * 0.85,
                lag = 0.4 + r.nextDouble() * 2.2,
                len = 5.0 + r.nextDouble() * 7.0,
                half = 0.16 + r.nextDouble() * 0.2,
                speed = 0.12f + r.nextFloat() * 0.1f,
                blue = i % 3 == 0,
            )
        }
    } else emptyList()

    // --- Sammeln -----------------------------------------------------------------------------------------------------

    /** Punkt der tief zurückgenommenen Klinge (echte Klingenlage, sonst geschätzt hinter der rechten Hüfte). */
    private fun bladePoint(): Vec3d {
        BladeAnchors.of(owner)?.let { return it.base.lerp(it.tip, 0.55) }
        val base = owner?.entityPos ?: origin
        return base.add(fwd.multiply(-0.9)).add(side.multiply(-0.8)).add(0.0, 0.7, 0.0)
    }

    // --- Stoß --------------------------------------------------------------------------------------------------------

    private fun frontDist(t: Float): Double = min(reach, arg.toDouble() * t)

    private fun smooth(x: Double): Double = x.coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }

    /** Halbe Breite der Wand: schmal an der Klinge, füllt nach ~12 Blöcken den ganzen Mittelgang. */
    private fun halfWidth(front: Double): Double = 2.2 + 5.6 * smooth(front / 12.0)

    private fun wallHeight(front: Double): Double = 1.8 + 3.4 * smooth(front / 10.0)

    /** Punkt auf der Wand: [v] quer (-1..1), [h] Höhe (0..1), [back] Blöcke hinter der Vorderkante. */
    private fun wallPt(front: Double, v: Double, h: Double, back: Double): Vec3d {
        val w = halfWidth(front)
        val bow = w * 0.42 * (1.0 - v * v)
        // Die Oberkante rollt leicht nach vorn über (wie eine brechende Welle), unten schleift sie am Boden.
        val curl = 0.9 * h * h * h
        return origin
            .add(fwd.multiply(front + bow + curl - back))
            .add(side.multiply(v * w))
            .add(0.0, 0.05 + h * wallHeight(front), 0.0)
    }

    override fun tick(world: ClientWorld) {
        val r = random()
        if (mode == 1) {
            if (age > life - 3) return
            val target = bladePoint()
            repeat((6 * particlesAllowed()).toInt().coerceAtLeast(1)) {
                val ang = r.nextDouble() * PI * 2
                val dist = arg * (0.7 + r.nextDouble() * 0.5)
                val from = origin.add(cos(ang) * dist, 0.2 + r.nextDouble() * 3.6, sin(ang) * dist)
                val v = target.subtract(from).multiply(0.075)
                world.addParticleClient(if (r.nextInt(4) == 0) ParticleTypes.WHITE_ASH else ParticleTypes.SNOWFLAKE, from.x, from.y, from.z, v.x, v.y, v.z)
            }
            return
        }
        val front = frontDist(age.toFloat())
        if (front >= reach - 0.5) return
        val w = halfWidth(front)
        val hgt = wallHeight(front)
        repeat((12 * particlesAllowed()).toInt().coerceAtLeast(1)) {
            val v = r.nextDouble() * 2 - 1
            val p = origin.add(fwd.multiply(front - r.nextDouble() * 2.0)).add(side.multiply(v * w)).add(0.0, 0.1 + r.nextDouble() * hgt, 0.0)
            val vel = fwd.multiply(0.75 + r.nextDouble() * 0.55).add(0.0, (r.nextDouble() - 0.3) * 0.08, 0.0)
            world.addParticleClient(if (r.nextInt(3) == 0) ParticleTypes.CLOUD else ParticleTypes.SNOWFLAKE, p.x, p.y, p.z, vel.x, vel.y, vel.z)
        }
    }

    override fun render(d: VfxDraw, matrices: MatrixStack, t: Float) {
        val fx = AriusClientConfig.fx.coerceIn(0f, 1f)
        if (fx <= 0.01f) return
        if (mode == 1) renderGather(d, t, fx) else renderBlast(d, t, fx)
    }

    /** Kamerazugewandter, an beiden Enden weich zugespitzter Streifen entlang einer Punktfolge. */
    private fun strip(d: VfxDraw, pts: List<Vec3d>, half: Double, layer: RenderLayer, color: Int, uScroll: Float) {
        if (pts.size < 2) return
        val a = (color ushr 24) / 255f
        if (a <= 0.01f) return
        val vc = d.buffer(layer)
        val n = pts.size - 1
        for (i in 0 until n) {
            val p0 = pts[i]
            val p1 = pts[i + 1]
            val tang = p1.subtract(p0).let { if (it.lengthSquared() < 1e-6) fwd else it.normalize() }
            val s = d.camForward.crossProduct(tang).let { if (it.lengthSquared() < 1e-5) side else it.normalize() }
            val f0 = sin(PI * i / n).toFloat()
            val f1 = sin(PI * (i + 1) / n).toFloat()
            val h0 = half * (0.25 + 0.75 * f0)
            val h1 = half * (0.25 + 0.75 * f1)
            val c0 = withAlpha(color, a * f0)
            val c1 = withAlpha(color, a * f1)
            val u0 = i / n.toFloat() + uScroll
            val u1 = (i + 1) / n.toFloat() + uScroll
            with(d) { vc.put(p0.add(s.multiply(-h0)), u0, 0f, c0) }
            with(d) { vc.put(p0.add(s.multiply(h0)), u0, 1f, c0) }
            with(d) { vc.put(p1.add(s.multiply(h1)), u1, 1f, c1) }
            with(d) { vc.put(p1.add(s.multiply(-h1)), u1, 0f, c1) }
        }
    }

    private fun renderGather(d: VfxDraw, t: Float, fx: Float) {
        if (owner?.isRemoved == true) return
        val k = (t / 4f).coerceIn(0f, 1f) * (1f - ((t - (life - 2.5f)) / 2.5f).coerceIn(0f, 1f)) * fx
        if (k <= 0.01f) return
        val g = (t / life.coerceAtLeast(1)).coerceIn(0f, 1f).toDouble()
        val blade = bladePoint()
        val feet = (owner?.entityPos ?: origin).add(0.0, 0.06, 0.0)
        // Weicher Sog-Ring am Boden, der sich um die Füße zusammenzieht.
        val ringR = arg * (1.0 - 0.78 * smooth(g))
        d.ring(VfxLayers.GLOW_ADD, feet, X, Z, (ringR - 0.55).coerceAtLeast(0.1), ringR + 0.25,
            withAlpha(ICE, 0f), withAlpha(WHITE, 0.55f * k), segments = 48)
        d.disc(VfxLayers.GLOW_ADD, feet, X, Z, ringR * 0.9, withAlpha(ICE_DEEP, 0.12f * k))
        // Breite Frostbänder ziehen spiralig in die Klinge, jedes als weicher Kometenschweif.
        for (st in streams) {
            val travel = 13f
            val local = ((t - st.delay) % (travel + 3f)).let { if (t < st.delay) -1f else it }
            if (local < 0f || local > travel) continue
            val head = (local / travel).toDouble()
            val pts = ArrayList<Vec3d>(14)
            for (j in 0..13) {
                val s = (head - 0.38 + 0.38 * j / 13.0).coerceIn(0.0, 1.0)
                val ang = st.angle + st.spin * s
                val rad = st.radius * (1.0 - s)
                val spiral = feet.add(cos(ang) * rad, st.height * (1.0 - s) + 0.4, sin(ang) * rad)
                pts.add(spiral.lerp(blade, s * s))
            }
            val fade = (1f - head.toFloat() * 0.35f) * k
            strip(d, pts, st.width * 2.4, VfxLayers.FLOW_ALPHA, withAlpha(0xFFA9D2EE.toInt(), 0.42f * fade), -t * 0.08f)
            strip(d, pts, st.width, VfxLayers.FLOW_ADD, withAlpha(if (st.bright) WHITE else ICE, 0.8f * fade), -t * 0.12f)
        }
        // Gesammelte Kraft an der Klinge: ein weicher, wachsender Kern (kein Blitz, kein Strahlenkranz).
        val core = 0.35 + 0.9 * smooth(g)
        d.billboard(VfxLayers.GLOW_ADD, blade, core * 2.2, withAlpha(ICE, 0.55f * k))
        d.billboard(VfxLayers.FLARE_ADD, blade, core, withAlpha(WHITE, 0.75f * k))
    }

    private fun renderBlast(d: VfxDraw, t: Float, fx: Float) {
        val front = frontDist(t)
        val tEnd = (reach / arg.toDouble().coerceAtLeast(0.1)).toFloat()
        val k = (t / 1.5f).coerceIn(0f, 1f) * (1f - ((t - tEnd) / 8f).coerceIn(0f, 1f)) * fx
        if (k <= 0.01f) return
        val w = halfWidth(front)
        val cols = 18

        /** Gekrümmtes Band quer über den Gang zwischen den Höhen [h0] und [h1], [back] Blöcke hinter der Front. */
        fun curtain(layer: RenderLayer, h0: Double, h1: Double, back: Double, color: Int, edgeAlpha: Float, uTile: Float, uOffset: Float) {
            val a = (color ushr 24) / 255f
            if (a <= 0.01f) return
            val vc = d.buffer(layer)
            for (i in 0 until cols) {
                val v0 = -1.0 + 2.0 * i / cols
                val v1 = -1.0 + 2.0 * (i + 1) / cols
                val e0 = sin(PI * i / cols).toFloat().let { it * it }
                val e1 = sin(PI * (i + 1) / cols).toFloat().let { it * it }
                val u0 = uOffset + uTile * i / cols
                val u1 = uOffset + uTile * (i + 1) / cols
                with(d) { vc.put(wallPt(front, v0, h0, back), u0, 0f, withAlpha(color, a * e0 * edgeAlpha)) }
                with(d) { vc.put(wallPt(front, v0, h1, back), u0, 1f, withAlpha(color, a * e0)) }
                with(d) { vc.put(wallPt(front, v1, h1, back), u1, 1f, withAlpha(color, a * e1)) }
                with(d) { vc.put(wallPt(front, v1, h0, back), u1, 0f, withAlpha(color, a * e1 * edgeAlpha)) }
            }
        }

        // 1) Körper der Windwand: zwei gestaffelte, nach oben ausdünnende Vorhänge aus Eisblau (deckend, lesbar vor Schnee)
        //    und darüber helle Windbahnen, die quer über die Wand ziehen.
        val rows = 4
        for (r in 0 until rows) {
            val h0 = r / rows.toDouble()
            val h1 = (r + 1) / rows.toDouble()
            val up = 1f - r / rows.toFloat() * 0.55f
            curtain(VfxLayers.FLOW_ALPHA, h0, h1, 1.6, withAlpha(0xFF8CC0E6.toInt(), 0.50f * up * k), 0.75f, 2.2f, t * 0.09f + r * 0.31f)
            curtain(VfxLayers.FLOW_ALPHA, h0, h1, 0.0, withAlpha(0xFFC4E0F4.toInt(), 0.58f * up * k), 0.75f, 2.6f, -t * 0.11f + r * 0.47f)
            curtain(VfxLayers.FLOW_ADD, h0, h1, 0.35, withAlpha(WHITE, 0.7f * up * k), 0.5f, 3.0f, t * 0.16f + r * 0.23f)
        }
        // 2) Vorderkante: weiße Schneide auf einem weichen Marinesaum, damit die Front auch vor hellem Grund klar steht.
        val edge = ArrayList<Vec3d>(cols + 1)
        val crest = ArrayList<Vec3d>(cols + 1)
        for (i in 0..cols) {
            val v = -1.0 + 2.0 * i / cols
            edge.add(wallPt(front, v, 0.08, -0.15))
            crest.add(wallPt(front, v, 0.97, -0.1))
        }
        // Erst ein weicher Marinesaum, darüber eine deckende Frostkante (sichtbar auch vor Schnee, wo additives Weiß
        // verschwindet), darauf der helle Glanz.
        strip(d, crest, 0.95, AriusLayers.INK, withAlpha(0xFF143C66.toInt(), 0.34f * k), 0f)
        strip(d, crest, 0.7, VfxLayers.FLOW_ALPHA, withAlpha(0xFFEAF6FF.toInt(), 0.8f * k), -t * 0.2f)
        strip(d, crest, 0.5, VfxLayers.GLOW_ADD, withAlpha(WHITE, 0.9f * k), 0f)
        strip(d, edge, 0.7, VfxLayers.FLOW_ALPHA, withAlpha(0xFFD6ECFA.toInt(), 0.6f * k), -t * 0.2f)
        strip(d, edge, 0.5, VfxLayers.GLOW_ADD, withAlpha(ICE, 0.75f * k), 0f)
        // 3) Weiche Windbahnen hinter der Front (zeigen Richtung und Wucht).
        val hgt = wallHeight(front)
        for (s in streaks) {
            val tail = front - s.lag
            if (tail <= 0.5) continue
            val head = origin.add(fwd.multiply(tail + w * 0.42 * (1.0 - s.across * s.across))).add(side.multiply(s.across * w * 0.92)).add(0.0, 0.1 + s.height * hgt, 0.0)
            val from = head.subtract(fwd.multiply(min(s.len, tail)))
            d.band(VfxLayers.FLOW_ADD, from, head, UP, s.half, withAlpha(if (s.blue) ICE else WHITE, 0f), withAlpha(WHITE, 0.55f * k), uScale = 0.35f, uOffset = -t * s.speed)
            if (s.blue) d.band(VfxLayers.FLOW_ALPHA, from, head, UP, s.half * 1.8, withAlpha(0xFF9CC9E8.toInt(), 0f), withAlpha(0xFF9CC9E8.toInt(), 0.32f * k), uScale = 0.3f, uOffset = -t * s.speed)
        }
        // 4) Bodennaher Schneeschleier unter der Front (die Wand schleift über den Boden).
        val skirt = origin.add(fwd.multiply(front - 0.6)).add(0.0, 0.25, 0.0)
        d.band(VfxLayers.GLOW_ADD, skirt.add(side.multiply(-w)), skirt.add(side.multiply(w)), fwd, 1.1, withAlpha(WHITE, 0.35f * k), withAlpha(WHITE, 0.35f * k))
    }
}
