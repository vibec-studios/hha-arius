package dev.henny.hha_arius.client.model.nivaris

import dev.henny.hha_arius.HhaArius
import dev.henny.hha_arius.boss.AriusTimings
import dev.henny.hha_arius.boss.EntrancePath
import dev.henny.hha_arius.boss.NivarisEntity
import dev.henny.hha_arius.boss.NivarisMode
import dev.henny.hha_arius.boss.NivarisPose
import dev.henny.hha_arius.boss.NivarisShape
import dev.henny.hha_arius.client.fx.DragonVeil
import net.minecraft.client.model.ModelPart
import net.minecraft.client.render.Frustum
import net.minecraft.client.render.RenderLayer
import net.minecraft.client.render.RenderLayers
import net.minecraft.client.render.command.OrderedRenderCommandQueue
import net.minecraft.client.render.command.RenderCommandQueue
import net.minecraft.client.render.entity.EntityRendererFactory
import net.minecraft.client.render.entity.LivingEntityRenderer
import net.minecraft.client.render.state.CameraRenderState
import net.minecraft.client.util.math.MatrixStack
import net.minecraft.util.Identifier
import net.minecraft.util.math.MathHelper
import org.joml.Matrix3f
import org.joml.Quaternionf
import java.util.WeakHashMap
import kotlin.math.sin

/**
 * Renderer der Drachin als Schlangendrache: setzt Kopf, 40 Glieder, Läufe, Schwingen und Schwanzfächer einzeln auf den
 * Körper, den [NivarisBody] je Frame berechnet (Matrix je Teil, die Teile selbst bleiben unverdreht). Farbtextur als
 * Cutout (Membranlöcher), darüber die drei Leuchtschichten mit denselben UVs: Augen + Hornspitzen
 * ([NivarisEntity.eyeGlow], heller bei [NivarisEntity.lead]), Kehle + Maul + Herzkern ([NivarisEntity.throatGlow]) und
 * die Resonanzlinien (nur bei [NivarisEntity.resonance]).
 *
 * Auflösen und Entstehen ([NivarisEntity.veil], Solvane als Licht): Teil für Teil schrumpft der Körper von der
 * Schwanzspitze zum Kopf (beim Entstehen umgekehrt) und leuchtet dabei weiß auf; Lichtschein, Funken und Splitter an
 * der Stelle jedes Teils zeichnet [DragonVeil]. Cutout kann nicht ausblenden, daher Schrumpfen + Leuchtüberzug.
 *
 * Der Körper reicht bis zu 96 Blöcke von der Entity weg (an der Nadel noch weiter): Culling ist aus, gezeichnet wird
 * immer, solange der Client die Entity kennt.
 */
class NivarisRenderer(context: EntityRendererFactory.Context) :
    LivingEntityRenderer<NivarisEntity, NivarisRenderState, NivarisModel>(context, NivarisModel(context.getPart(NivarisRenderers.LAYER)), 3.2f) {

    private val texture = HhaArius.id("textures/entity/nivaris.png")
    private val eyesLayer = RenderLayers.eyes(HhaArius.id("textures/entity/nivaris_glow_eyes.png"))
    private val heartLayer = RenderLayers.eyes(HhaArius.id("textures/entity/nivaris_glow_heart.png"))
    private val resonanceLayer = RenderLayers.eyes(HhaArius.id("textures/entity/nivaris_resonance.png"))

    /** Leuchtüberzug beim Auflösen: dieselbe Farbtextur, selbstleuchtend und weiß-eisig getönt. */
    private val sheenLayer = RenderLayers.eyes(texture)

    /** Weiche Überblendung Boden ↔ Flug je Entity (Flag wechselt sofort, das Modell nicht). */
    private val flyBlend = WeakHashMap<NivarisEntity, FloatArray>()

    /** Weiche Überblendung der Flügelöffnung je Entity (verhindert hartes Umschnappen beim Landen/Posenwechsel). */
    private val wingBlend = WeakHashMap<NivarisEntity, FloatArray>()

    /** Körper (Spur, Überblendung) je Entity. */
    private val bodies = WeakHashMap<NivarisEntity, NivarisBody>()

    private val rot = Quaternionf()
    private val m3 = Matrix3f()

    override fun createRenderState() = NivarisRenderState()
    override fun getTexture(state: NivarisRenderState): Identifier = texture

    override fun updateRenderState(entity: NivarisEntity, state: NivarisRenderState, tickDelta: Float) {
        super.updateRenderState(entity, state, tickDelta)
        val pose = entity.pose
        state.bossPose = pose
        state.previousPose = entity.previousPose
        state.poseTime = (entity.age - entity.poseChangedAge) + tickDelta
        state.windup = (if (entity.windup > 0) entity.windup else AriusTimings.NIVARIS_WINDUP.getOrElse(pose) { 0 }).toFloat()
        state.walk = entity.walkAmount
        state.walkPhase = entity.walkPhase
        state.throatGlow = entity.throatGlow
        state.eyeGlow = entity.eyeGlow
        state.lead = entity.lead
        state.resonance = entity.resonance
        state.mode = entity.mode
        state.wingTuck = entity.wingTuckAt(tickDelta)
        state.spireGrip = 0f
        state.shade = entity.shadeAt(tickDelta)
        // Flug-Überblendung: etwa 10 Ticks von Boden zu Luft und zurück.
        val now = entity.age + tickDelta
        val blend = flyBlend.getOrPut(entity) { floatArrayOf(if (entity.flying) 1f else 0f, now) }
        val dt = MathHelper.clamp(now - blend[1], 0f, 5f)
        val target = if (entity.flying) 1f else 0f
        val step = dt * 0.1f
        blend[0] = if (blend[0] < target) minOf(target, blend[0] + step) else maxOf(target, blend[0] - step)
        blend[1] = now
        state.fly = blend[0]
        model.pose(state)
        // Smooth wing spread across abrupt pose changes (e.g. LAND braking -> LIE_DOWN at touchdown) so wings never snap or kink.
        val rawWing = MathHelper.clamp(state.p[NivarisModel.WING], 0f, 1f) * (1f - state.wingTuck)
        val wb = wingBlend.getOrPut(entity) { floatArrayOf(rawWing, now) }
        val wdt = MathHelper.clamp(now - wb[1], 0f, 5f)
        val wStep = wdt * (if (rawWing < wb[0]) 1f / 12f else 1f / 7f)
        wb[0] = if (wb[0] < rawWing) minOf(rawWing, wb[0] + wStep) else maxOf(rawWing, wb[0] - wStep)
        wb[1] = now
        state.wingOpen = wb[0]
        bodies.getOrPut(entity) { NivarisBody(model) }.update(entity, state, tickDelta)
        dev.henny.hha_arius.client.fx.DragonHits.update(entity.id, state)
        // Schleier: je Teil Maßstab und Leuchten; die Lage geht an DragonVeil (Lichtschein, Funken, Splitter).
        val veil = entity.veilAt(tickDelta)
        state.veil = veil
        for (j in 0 until DragonVeil.PARTS) {
            val l = DragonVeil.progress(veil, j)
            state.shrink[j] = DragonVeil.shrink(l)
            state.sheen[j] = DragonVeil.sheen(l)
        }
        if (state.bodyReady && (veil > 0f || DragonVeil.tracks(entity.id))) DragonVeil.update(entity.id, entity.entityWorld.time, state, veil)
    }

    override fun render(state: NivarisRenderState, matrices: MatrixStack, queue: OrderedRenderCommandQueue, cameraState: CameraRenderState) {
        if (!state.bodyReady || state.invisible || state.veil >= 1f) return
        val overlay = getOverlay(state, 0f)
        model.openJaw(state.p[NivarisModel.JAW])
        model.animateChildren(state)
        draw(queue, matrices, state, model.getLayer(texture), overlay, shadeColor(state.shade), ALL, state.shade < 0.5f)
        val batch = queue.getBatchingQueue(1)
        // Augen: Grundglimmen, eyeGlow hebt; führt sie den Takt, leuchten sie heller und pulsieren ruhig.
        var eyes = 0.3f + state.eyeGlow / 100f * 0.7f
        if (state.lead) eyes = 0.85f + 0.15f * sin(state.age * 0.18f)
        glow(batch, matrices, state, eyesLayer, eyes, HEAD)
        // Kehle, Maul und Herzkern: kaum sichtbar in Ruhe, beim Atemholen hell mit leichtem Flackern.
        val throat = state.throatGlow / 100f
        glow(batch, matrices, state, heartLayer, 0.1f + throat * 0.9f * (0.92f + 0.08f * sin(state.age * 0.9f)), FRONT)
        if (state.resonance) glow(batch, matrices, state, resonanceLayer, 0.8f + 0.2f * sin(state.age * 0.25f), ALL)
        // Leuchtüberzug der Teile, die gerade zerfallen oder entstehen (Farbe je Teil aus state.sheen).
        if (state.veil > 0f) draw(batch, matrices, state, sheenLayer, net.minecraft.client.render.OverlayTexture.DEFAULT_UV, SHEEN, ALL, false)
    }

    /**
     * Farbe des Körpers: weiß (unverändert) bis tiefes Marineblau für die Sturm-Silhouette. Voll silhouettiert ohne
     * Weltlicht, damit die Form überall gleich dunkel steht und nur Nebel und Schneesturm sie aufhellen.
     */
    private fun shadeColor(shade: Float): Int {
        if (shade <= 0.001f) return -1
        val k = MathHelper.clamp(shade, 0f, 1f)
        fun ch(target: Int) = MathHelper.lerp(k, 255f, target.toFloat()).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(SHADE_R) shl 16) or (ch(SHADE_G) shl 8) or ch(SHADE_B)
    }

    private fun glow(q: RenderCommandQueue, matrices: MatrixStack, state: NivarisRenderState, layer: RenderLayer, alpha: Float, which: Int) {
        val a = (MathHelper.clamp(alpha, 0f, 1f) * 255f).toInt()
        if (a <= 2) return
        draw(q, matrices, state, layer, net.minecraft.client.render.OverlayTexture.DEFAULT_UV, (a shl 24) or 0xFFFFFF, which, false)
    }

    /** Alle (oder einige) Teile auf den Körper setzen. [lit] = Weltlicht je Glied, sonst voll leuchtend. */
    private fun draw(q: RenderCommandQueue, matrices: MatrixStack, s: NivarisRenderState, layer: RenderLayer, overlay: Int, color: Int, which: Int, lit: Boolean) {
        val m = model
        val scale = NivarisShape.SCALE
        fun light(i: Int) = if (lit) s.lights[i] else FULL
        val sheenPass = color == SHEEN
        // Teil j sichtbar? Im Überzug nur Teile im Übergang, mit eigener Helligkeit; sonst alle nicht ganz geschrumpften.
        fun shown(j: Int) = if (sheenPass) s.sheen[j] > 0.01f && s.shrink[j] > 0.02f else s.shrink[j] > 0.02f
        fun tint(j: Int) = if (sheenPass) ((MathHelper.clamp(s.sheen[j], 0f, 1f) * 255f).toInt() shl 24) or SHEEN_RGB else color

        // Kopf (mit Kiefer).
        if (shown(0)) {
            matrices.push()
            matrices.translate(s.px[0], s.py[0], s.pz[0])
            orient(matrices, s.headFrame, 0)
            val k = scale * s.shrink[0]
            matrices.scale(k, k, k)
            q.submitModelPart(m.head, matrices, layer, light(0), overlay, null, tint(0), null)
            matrices.pop()
        }
        if (which == HEAD) return

        val count = if (which == FRONT) 6 else NivarisShape.SEGMENTS
        for (i in 0 until count) {
            if (!shown(i + 1)) continue
            matrices.push()
            matrices.translate(s.px[i], s.py[i], s.pz[i])
            orient(matrices, s.frame, i * 9)
            // Beim Auflösen schrumpft das Glied (mit Läufen und Schwingen) zu seinem vorderen Gelenk.
            val k = s.shrink[i + 1]
            if (k < 1f) matrices.scale(k, k, k)
            val g = scale * s.girth[i]
            val st = s.stretch[i]
            // Etwas länger als der Abstand, damit an Biegungen keine Fugen aufgehen.
            matrices.scale(g, g, scale * st * 1.03f)
            q.submitModelPart(m.glied(i), matrices, layer, light(i), overlay, null, tint(i + 1), null)
            if (which == ALL) attachments(q, matrices, s, i, layer, light(i), overlay, tint(i + 1), s.girth[i], st)
            matrices.pop()
        }
        if (which != ALL) return

        // Schwanzfächer am letzten Punkt, unverjüngt (für den Endquerschnitt gebaut).
        val last = NivarisShape.SEGMENTS
        if (!shown(DragonVeil.PARTS - 1)) return
        matrices.push()
        matrices.translate(s.px[last], s.py[last], s.pz[last])
        orient(matrices, s.frame, (last - 1) * 9)
        val k = scale * s.shrink[DragonVeil.PARTS - 1]
        matrices.scale(k, k, k)
        q.submitModelPart(m.tailFan, matrices, layer, light(last), overlay, null, tint(DragonVeil.PARTS - 1), null)
        matrices.pop()
    }

    /** Läufe und Schwingen im Raum ihres Glieds (Ansatzstellen aus tools/assets/nivaris_model.py, ATTACH). */
    private fun attachments(
        q: RenderCommandQueue, matrices: MatrixStack, s: NivarisRenderState, i: Int, layer: RenderLayer, light: Int, overlay: Int, color: Int,
        girth: Float, stretch: Float,
    ) {
        val p = s.p
        val m = model
        val returnCling = s.mode == NivarisMode.RETURN_COIL
        when (i) {
            NivarisShape.WING_GLIED -> {
                // Seit 1.15.16 (Spieler: „die Flügel sind manchmal falsch herum“): Die alte Faltung drehte die Schwinge mit
                // pitch 180° um den eigenen Knochen. Beim Öffnen/Schließen kippte die Haut dabei durch die Senkrechte, im
                // Liegen zeigte die Unterseite nach oben und der Knochen stand wie ein Stock nach hinten. Jetzt: der Knochen
                // schwenkt waagerecht nach hinten an die Flanke (yaw), die Haut klappt um den Knochen nach oben über den
                // Rücken (pitch 0 bis etwa 70°). Die Oberseite zeigt in jeder Zwischenlage nach außen bzw. oben, nie nach unten.
                val w = MathHelper.clamp(s.wingOpen, 0f, 1f)
                val flap = MathHelper.clamp(p[NivarisModel.FLAP], -1.2f, 1.2f) * (1f - s.wingTuck)
                val tight = maxOf(MathHelper.clamp(p[NivarisModel.TIGHT], 0f, 1f), s.wingTuck)
                val deg = MathHelper.RADIANS_PER_DEGREE
                val flapYaw = (if (flap > 0f) 6f * flap else -4f * flap) * deg
                // Am Boden und beim Aufsetzen reicht der Abschlag höchstens so weit, dass die Spitzen (rund 9 Blöcke vom
                // Schultergelenk) über dem Schnee bleiben, statt wie ein Stock hineinzustechen.
                val grounded = s.mode == NivarisMode.NORMAL && (s.fly < 0.99f || s.bossPose == NivarisPose.LAND)
                val flapRoll = ((if (flap > 0f) 40f * flap else 34f * flap).let { if (grounded) maxOf(it, -14f) else it }) * deg
                val foldYaw = (82f - 2f * tight) * deg
                val foldRoll = (4f + 2f * tight) * deg
                val foldPitch = (66f + 8f * tight) * deg
                // When rearing on the ground (e.g. ROAR), WING_GLIED pitches up so backward yaw aims wingtips into snow;
                // lift open wings cleanly upward proportional to the segment's rear-up slope.
                val segBackY = s.frame[i * 9 + 7]
                val rearWingLift = if (s.mode == NivarisMode.NORMAL && s.fly < 0.5f && segBackY < -0.15f)
                    (-segBackY - 0.15f).coerceAtMost(0.75f) * 52f * deg * w else 0f
                val roll = MathHelper.lerp(w, foldRoll, flapRoll) + rearWingLift
                val yaw = MathHelper.lerp(w, foldYaw, flapYaw)
                val pitch = MathHelper.lerp(w, foldPitch, 0f)
                // Angelegt ganz zusammengeschoben: kürzerer Knochen an der Flanke, die Haut nur als schmaler Fächer über dem Rücken.
                val memFold = if (returnCling) 1f else (1f - w)
                // Angelegt liegt der Knochen entlang des Rumpfs nach hinten. Fällt der Rücken hinter der Schulter ab (Brust
                // aufgerichtet), hebt er sich um dieselbe Neigung, damit die Schwinge über der Flanke bleibt statt im Schnee.
                val foldLift = if (s.mode == NivarisMode.NORMAL)
                    ((kotlin.math.asin((-segBackY).coerceIn(0f, 0.9f).toDouble()).toFloat() + 6f * deg) * (1f - w)) else 0f
                for (sgn in intArrayOf(1, -1)) {
                    // An der Nadel dieselbe Faltung, eng angelegt (Oberseite nach außen, nicht wie früher pitch 165° kopfüber).
                    val r = if (returnCling) Quaternionf().rotationZYX(sgn * 6f * deg, sgn * 84f * deg, 74f * deg)
                        else Quaternionf().rotationX(foldLift).mul(Quaternionf().rotationZYX(sgn * roll, sgn * yaw, pitch))
                    limb(q, matrices, if (sgn > 0) m.wingR else m.wingL, -6f * sgn, -6f, 4f, r, girth, stretch, layer, light, overlay, color, foldAmount = memFold)
                }
            }
            NivarisShape.FORE_GLIED, NivarisShape.HIND_GLIED -> {
                val fore = i == NivarisShape.FORE_GLIED
                for (side in 0..1) {
                    val right = side == 1
                    val index = (if (fore) 0 else 2) + side
                    val x = (if (right) -1 else 1) * (if (fore) 7f else 6f)
                    val part = if (fore) (if (right) m.foreR else m.foreL) else (if (right) m.hindR else m.hindL)
                    val rotation = NivarisLegs.rotation(s, fore, right, s.legFolds[index])
                    limb(q, matrices, part, x, 3f, 8f, rotation, girth, stretch, layer, light, overlay, color)
                }
            }
        }
    }

    private fun limb(
        q: RenderCommandQueue, matrices: MatrixStack, part: ModelPart, x: Float, y: Float, z: Float, r: Quaternionf, girth: Float, stretch: Float,
        layer: RenderLayer, light: Int, overlay: Int, color: Int, foldAmount: Float = 0f,
    ) {
        matrices.push()
        // Ansatzpunkt im verjüngten Gliedraum, das Teil selbst unverjüngt und ohne die Längsdehnung des Glieds.
        matrices.translate(x / 16f, y / 16f, z / 16f)
        matrices.scale(1f / girth, 1f / girth, 1f / (stretch * 1.03f))
        matrices.multiply(r)
        // In the perch the membrane is pleated against the trailing bones and smoothly unfurls on roar/launch.
        if (foldAmount > 0.01f) {
            matrices.scale(1f - 0.34f * foldAmount, 1f, 1f - 0.62f * foldAmount)
        }
        q.submitModelPart(part, matrices, layer, light, overlay, null, color, null)
        matrices.pop()
    }

    /** Dreht den Modellraum auf den Rahmen (Spalten: Modell-x, Modell-y, Modell-z in Weltrichtung). */
    private fun orient(matrices: MatrixStack, f: FloatArray, at: Int) {
        m3.set(f[at], f[at + 1], f[at + 2], f[at + 3], f[at + 4], f[at + 5], f[at + 6], f[at + 7], f[at + 8])
        rot.setFromNormalized(m3)
        if (rot.isFinite) matrices.multiply(rot)
    }

    override fun getShadowRadius(state: NivarisRenderState): Float =
        if (state.mode != NivarisMode.NORMAL) 0f else super.getShadowRadius(state) * (1f - state.veil)

    override fun shouldRender(entity: NivarisEntity, frustum: Frustum, x: Double, y: Double, z: Double): Boolean = true

    override fun canBeCulled(entity: NivarisEntity): Boolean = false

    /**
     * Seit 1.12.0 (Crix: „Solvane ist am Ende des Shots einfach verschwunden“): EntityCulling prüft nur diese Box per
     * Sichtstrahl. Die echte Trefferbox steht in Szenen oft als Stellvertreter hinter Fels, der 96 Blöcke lange Körper ist
     * trotzdem im Bild. Eine Box über dem Limit der Mod (50 Blöcke) wird nie verdeckt-gecullt, auch nicht im Tick-Culling.
     */
    override fun getBoundingBox(entity: NivarisEntity): net.minecraft.util.math.Box = entity.boundingBox.expand(64.0)

    override fun hasLabel(entity: NivarisEntity, squaredDistance: Double): Boolean = false

    private companion object {
        const val ALL = 0
        const val HEAD = 1
        const val FRONT = 2
        const val FULL = 0xF000F0

        /** Marker-Farbe für den Leuchtüberzug in [draw] (Farbe kommt dann je Teil aus state.sheen). */
        const val SHEEN = 0x00E6F6FF
        const val SHEEN_RGB = 0xE6F6FF

        /** Neutrales dunkles Schattengrau der Sturm-Silhouette (klar lesbar im weißen Schneesturm, kein Blaustich). */
        const val SHADE_R = 0x1E
        const val SHADE_G = 0x24
        const val SHADE_B = 0x2C
    }
}
