package dev.henny.hha_arius.gametest

import dev.henny.hha.logic.boss.Cine
import dev.henny.hha_arius.boss.EirholmFight
import dev.henny.hha_arius.boss.EntrancePath
import dev.henny.hha_arius.boss.NivarisShape
import dev.henny.hha_arius.boss.ReturnCoil
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.minecraft.client.option.Perspective
import net.minecraft.util.math.MathHelper
import net.minecraft.util.math.Vec3d
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Sichtprüfung "dragon": nur mit -Darius.verify=dragon (siehe [VerifyKit]). Welche Abschnitte laufen, steht in
 * `-Darius.verify.scene=cut,air,ride` (Standard: alle). Bilder: `<szene>_<nnn>.png`.
 */
class VerifyDragon : FabricClientGameTest {
    override fun runTest(context: ClientGameTestContext) = VerifyKit.run(context, "dragon") {
        val scenes = System.getProperty("arius.verify.scene", "cut,air,ride").split(',').map { it.trim() }.toSet()
        if ("cut" in scenes) {
            cutToAerie()
            stopFight()
        }
        if ("air" in scenes) {
            airPhase()
            stopFight()
        }
        if ("coil" in scenes) {
            coilScene()
            stopFight()
        }
        if ("ride" in scenes) rideScene()
        if ("reveal" in scenes) {
            revealScene()
            stopFight()
        }
        if ("blade" in scenes) {
            bladeScene()
            stopFight()
        }
        if ("return" in scenes) {
            summitReturn()
            stopFight()
        }
        if ("pickup" in scenes) {
            startStage(2)
            tick(60)
            server { fight()?.let { f -> f.startDirector(f.scenes.collapse()) } }
            film("pickup_before", 900, 8) { client { c -> c.player?.hasVehicle() != true } }
            film("pickup_contact", 48, 2)
            stopFight()
        }
        if ("route" in scenes) routeScene()
        if ("carry" in scenes) {
            // Rammstoß, Wurf, Fang und Steigflug mit Arius' Aufsprung allein (Scenes.testPickupFlight), dichte Bilder.
            startFull()
            server { fight()?.let { f -> f.startDirector(f.scenes.testPickupFlight()) } }
            var paws = false
            var i = 0
            var t = 0
            while (t < 900) {
                shot("carry_%03d".format(i++))
                tick(3)
                t += 3
                // Sobald sie im Horst liegt (noch auf der vom Server geführten Bahn): Pfoten aus der Nähe.
                val lying = server {
                    val f = fight()
                    val d = f?.nivaris
                    d != null && !d.flying && d.pose == dev.henny.hha_arius.boss.NivarisPose.LIE_DOWN &&
                        d.entityPos.squaredDistanceTo(f.abs(Vec3d.of(dev.henny.hha_arius.arena.ArenaLayout.AERIE))) < 64.0
                }
                if (!paws && lying) {
                    paws = true
                    for ((n, angle) in listOf(4, 0, 4, 1).withIndex()) {
                        poseSideCam(Vec3d.ZERO, angle)
                        tick(2)
                        shot("carry_paws_$n")
                    }
                }
            }
            log("carry: $i frames, paws=$paws")
            stopFight()
        }
        if ("feet" in scenes) {
            feetScene()
            stopFight()
        }
        if ("continuity" in scenes) {
            val splitProp = System.getProperty("arius.verify.split", "both").lowercase()
            if (splitProp == "open" || splitProp == "both") {
                continuityScene(splitOpen = true)
                stopFight()
            }
            if (splitProp == "closed" || splitProp == "both") {
                continuityScene(splitOpen = false)
                stopFight()
            }
        }
    }

    /** Stage the actors on the summit immediately before filming the handoff to the blade. */
    private fun VerifyKit.summitReturn() {
        startFull()
        server { srv ->
            val f = fight() ?: return@server
            f.startDirector(emptySequence())
            Cine.end(f.audience())
            f.onSummit = true
            val c = f.abs(f.summitCenterRel)
            val p = player(srv)
            p.teleport(f.world, c.x + 3.0, c.y, c.z + 6.0, emptySet(), 180f, -10f, false)
            f.arius?.let { f.place(it, c) }
            if (f.nivaris == null) f.spawnNivaris(c.add(0.0, 2.0, 6.0), 0f)
        }
        settle(240)
        server { srv ->
            val f = fight() ?: return@server
            val c = f.abs(f.summitCenterRel)
            val p = player(srv)
            if (p.entityPos.squaredDistanceTo(c) > 18.0 * 18.0) {
                p.teleport(f.world, c.x + 3.0, c.y, c.z + 6.0, emptySet(), 180f, -10f, false)
            }
            f.arius?.let { f.place(it, c) }
            f.startDirector(f.scenes.finale())
        }
        val oldCoil = (0..500).map { EntrancePath.coil(1.0 - it / 500.0) }
            .zipWithNext().sumOf { (a, b) -> a.distanceTo(b) }
        val body = NivarisShape.SEGMENT * NivarisShape.SEGMENTS
        val returnPath = ReturnCoil.length
        check(returnPath >= body)
        log("Return coil: body=%.2f, old helix alone=%.2f, old with neck=%.2f..%.2f, new with neck=%.2f blocks"
            .format(body, oldCoil, oldCoil + legacyCoilNeck(0.0), oldCoil + legacyCoilNeck(1.0), returnPath))
        film("return", 190, 4)
    }

    /** Length of the previous return's neutral neck curve at the two ends of the raise blend. */
    private fun legacyCoilNeck(raise: Double): Double {
        val head = EntrancePath.HEAD_REST.lerp(EntrancePath.HEAD_RAISED, raise)
        val shoulder = EntrancePath.coil(1.0)
        val length = head.distanceTo(shoulder).coerceAtLeast(2.0)
        val direction = Vec3d(0.0, -0.20, 1.0).normalize()
            .lerp(EntrancePath.tangent(0.0).negate(), raise).normalize()
        val first = head.add(direction.multiply(0.37 * length))
        val second = shoulder.add(shoulder.subtract(EntrancePath.coil(0.995)).normalize().multiply(0.36 * length))
        return (0..24).map { i ->
            val t = i / 24.0
            head.lerp(first, t).lerp(first.lerp(second, t), t)
                .lerp(first.lerp(second, t).lerp(second.lerp(shoulder, t), t), t)
        }.zipWithNext().sumOf { (a, b) -> a.distanceTo(b) }
    }

    /** Solvane wird wieder zur Klinge: oben um die Eisspitze wie beim Auftritt. */
    private fun VerifyKit.bladeScene() {
        startFull()
        server { srv ->
            val f = fight() ?: return@server
            f.onSummit = true
            val c = f.abs(f.summitCenterRel)
            player(srv).teleport(f.world, c.x, c.y + 1.0, c.z + 6.0, emptySet(), 180f, -10f, false)
            f.arius?.let { a -> f.place(a, c.add(0.0, 0.2, -5.0)) }
            if (f.nivaris == null) f.spawnNivaris(c.add(0.0, 2.0, 6.0), 0f)
        }
        tick(120)
        settle(300)
        server { fight()?.let { f -> f.startDirector(f.scenes.finale()) } }
        film("blade", 420, 8)
    }

    /** Auftritt bis zur Landung und Aufsteigen der Spieler in dichten Bildern. */
    private fun VerifyKit.revealScene() {
        startFull()
        server { fight()?.let { f -> f.startDirector(dev.henny.hha_arius.boss.entrance(f)) } }
        film("reveal", 860, 12)
    }

    /** Vom Pfiff über den ganzen Ritt bis zum Abwurf: Bilder an jedem Hindernis, Tempo und Geländeabstand im Protokoll. */
    private fun VerifyKit.routeScene() {
        dev.henny.hha_arius.boss.RideSeats.testSeat = System.getProperty("arius.verify.seat")?.toIntOrNull()
        startStage(2)
        tick(60)
        var answers = 0
        val failing = System.getProperty("arius.verify.fail", "2,5").split(',').mapNotNull { it.trim().toIntOrNull() }.toSet()
        dev.henny.hha_arius.boss.Qte.testAnswer = { kind ->
            val n = answers++
            log("qte #$n $kind -> ${n !in failing}")
            n !in failing
        }
        server { fight()?.let { f -> f.startDirector(f.scenes.collapse()) } }
        // Gesamte Drehung der Flugrichtung beim Anflug (mehrere 360°-Schleifen fielen hier sofort auf).
        var turned = 0.0
        var lp: Vec3d? = null
        var lh: Vec3d? = null
        val measure = {
            server { fight()?.nivaris?.entityPos }?.let { q ->
                lp?.let { o ->
                    val m = Vec3d(q.x - o.x, 0.0, q.z - o.z)
                    if (m.lengthSquared() > 1e-3) {
                        val h = m.normalize()
                        lh?.let { b -> turned += Math.toDegrees(kotlin.math.acos(b.dotProduct(h).coerceIn(-1.0, 1.0))) }
                        lh = h
                    }
                }
                lp = q
            }
            Unit
        }
        film("pick", 900, 10, before = measure) { client { c -> c.player?.hasVehicle() != true } }
        film("pick2", 90, 6, before = measure)
        log("pick-up: total heading change %.0f deg".format(turned))
        val camMode = System.getProperty("arius.verify.cam", "")
        val sideCam = camMode == "side" || camMode == "rider"
        var straightDone = false
        var curveDone = false
        val route = dev.henny.hha_arius.boss.RideRoute.points()
        val arcs = dev.henny.hha_arius.boss.RideRoute.obstacleArcs
        var last: Vec3d? = null
        var lastSpeed = 0.0
        var maxSpeed = 0.0
        var maxAccel = 0.0
        var minClear = Double.MAX_VALUE
        var idx = 0
        var n = 0
        val shots = IntArray(arcs.size)
        var rolls = 0
        var lastTick = 0
        val seatAt = 620
        var sideOn = false
        while (n++ < 2600 && client { c -> c.player?.hasVehicle() == true }) {
            val pos = server { fight()?.nivaris?.entityPos } ?: break
            val rel = server { fight()?.let { pos.subtract(it.origin.x.toDouble(), it.origin.y.toDouble(), it.origin.z.toDouble()) } } ?: break
            var best = Double.MAX_VALUE
            for (k in maxOf(0, idx - 8)..minOf(route.size - 1, idx + 40)) {
                val dq = route[k].squaredDistanceTo(rel)
                if (dq < best) { best = dq; idx = k }
            }
            val s = idx * 0.5
            val serverTick = server { it.ticks }
            last?.let {
                val dt = (serverTick - lastTick).coerceAtLeast(1)
                val v = it.distanceTo(pos) / dt
                maxSpeed = maxOf(maxSpeed, v)
                if (n > 3 && dt == 1) maxAccel = maxOf(maxAccel, kotlin.math.abs(v - lastSpeed))
                lastSpeed = v
            }
            lastTick = serverTick
            last = pos
            // Nahaufnahme von Arius auf ihrem Kopf: einmal im ruhigen Flug, einmal während eines Prompts.
            if (camMode == "rider" && !straightDone && s in 425.0..460.0) {
                straightDone = true
                poseBurst("straight")
            }
            if (camMode == "rider" && !curveDone && s in 655.0..690.0) {
                curveDone = true
                poseBurst("curve")
            }
            if (camMode != "rider" && (n == 240 || n == seatAt)) {
                server { Cine.start(listOf(player(it))) }
                repeat(5) { k ->
                    headCam()
                    tick(2)
                    shot("seat%d_%d".format(if (n == 240) 0 else 1, k))
                }
                server { Cine.end(listOf(player(it))) }
                tick(2)
            }
            val top = server { srv -> player(srv).entityWorld.getTopY(net.minecraft.world.Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, kotlin.math.floor(pos.x).toInt(), kotlin.math.floor(pos.z).toInt()).toDouble() }
            val near = arcs.indexOfFirst { kotlin.math.abs(it - s) < 13.0 }
            if (top > -60.0 && near < 0) minClear = minOf(minClear, pos.y - top)
            val cine = client { dev.henny.hha.client.cine.CinePlayer.active }
            if (cine && !sideOn) {
                if (n % 3 == 0) shot("roll_%03d".format(rolls++))
            } else {
                lookAlong()
                if (sideCam) {
                    val want = arcs.any { kotlin.math.abs(it - s) < 34.0 }
                    if (want && !sideOn) {
                        sideOn = true
                        server { Cine.start(listOf(player(it))) }
                    } else if (!want && sideOn) {
                        sideOn = false
                        server { Cine.end(listOf(player(it))) }
                    }
                    if (want) { if (camMode == "rider") riderCam() else rideCam(15.0, 5.0, 8.0) }
                }
                if (near >= 0 && n % 3 == 0 && shots[near] < 10) {
                    val third = !sideCam && near % 2 == 1
                    client { c -> c.options.perspective = if (third) Perspective.THIRD_PERSON_BACK else Perspective.FIRST_PERSON }
                    shot("ob%d_%02d".format(near, shots[near]++))
                    client { c -> c.options.perspective = Perspective.FIRST_PERSON }
                } else if (n % 90 == 0) {
                    shot("fly_%03d".format(n / 90))
                }
            }
            tick()
        }
        if (sideOn) server { Cine.end(listOf(player(it))) }
        log("ride: ticks=$n maxSpeed=%.3f maxAccel=%.3f minClear=%.1f".format(maxSpeed, maxAccel, minClear))
        var fall = 0
        film("drop", 260, 4, before = {
            if (fall++ % 8 == 0) log("fall %d player=%s".format(fall, client { c -> c.player?.entityPos?.let { fmt(it) } }))
        }) { phase() < EirholmFight.Phase.VAULT }
        film("after", 40, 10)
        val riders = server { fight()?.nivaris?.passengerList?.size }
        log("riders after drop on server: $riders, client vehicle: ${client { c -> c.player?.hasVehicle() }}")
        dev.henny.hha_arius.boss.Qte.testAnswer = null
    }

    private fun fmt(v: Vec3d) = "%.1f/%.1f/%.1f".format(v.x, v.y, v.z)

    private fun VerifyKit.stopFight() {
        cmd("hhaarius stop")
        cmd("effect clear @p")
        tick(60)
    }

    /** Standbilder alle [every] Ticks, solange [cond] gilt (höchstens [max] Ticks). */
    private fun VerifyKit.film(name: String, max: Int, every: Int = 12, before: () -> Unit = {}, cond: () -> Boolean = { true }) {
        var i = 0
        var t = 0
        while (t < max && cond()) {
            before()
            shot("${name}_%03d".format(i++))
            repeat(every) {
                before()
                tick()
            }
            t += every
        }
        log("$name: $i frames, phase=${phase()}")
    }

    /** Blick des Spielers auf die Drachin (damit Flug und Körper im Bild sind). */
    private fun VerifyKit.watchDragon() = client { c ->
        val p = c.player ?: return@client
        val d = c.world?.entities?.firstOrNull { it is dev.henny.hha_arius.boss.NivarisEntity } ?: return@client
        val dx = d.x - p.x
        val dy = d.y + 2.0 - p.eyeY
        val dz = d.z - p.z
        p.yaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
        p.pitch = MathHelper.clamp((-Math.toDegrees(atan2(dy, hypot(dx, dz)))).toFloat(), -70f, 70f)
        p.headYaw = p.yaw
    }

    /** Blick in Flugrichtung der Drachin, leicht nach unten auf den Dorn. */
    private fun VerifyKit.lookAlong() = client { c ->
        val p = c.player ?: return@client
        val d = p.vehicle ?: return@client
        p.yaw = d.yaw
        p.pitch = 8f
        p.headYaw = d.yaw
    }

    /** Schnitt → Tritt aus dem Tempel → Auftritt an der Nadel → Flug in den Horst → Abwurf. */
    private fun VerifyKit.cutToAerie() {
        startFull()
        server { fight()?.let { f -> f.startDirector(f.scenes.theCut()) } }
        film("cut", 2800, 12) { phase() in 0 until EirholmFight.Phase.GLACIER && client { c -> c.player?.hasVehicle() != true } }
        // Ritt in den Horst: Tick für Tick bis zum Abwurf, dann dichte Bilder und die Lagen im Protokoll.
        var guard = 0
        while (guard++ < 1200 && client { c -> c.player?.hasVehicle() == true }) {
            if (guard <= 34 && guard % 3 == 1) shot("carry_pickup_%02d".format(guard / 3))
            if (guard % 20 == 1) shot("carry_%03d".format(guard / 20))
            tick()
        }
        for (i in 0 until 14) {
            val sv = server { srv -> val f = fight(); "arius=%s ride=%s player=%s".format(f?.arius?.entityPos?.let { fmt(it) }, f?.arius?.hasVehicle(), fmt(player(srv).entityPos)) }
            val cl = client { c -> "player=%s".format(c.player?.entityPos?.let { fmt(it) }) }
            log("throw $i server[$sv] client[$cl]")
            shot("throw_%02d".format(i))
            tick(2)
        }
        film("cut2", 200, 12) { phase() in 0 until EirholmFight.Phase.GLACIER }
        film("cut_after", 60, 12)
    }

    private fun VerifyKit.airPhase() {
        startStage(2)
        tick(60)
        // Horst: Abstand zur Flugmitte und echte Blöcke auf der Flugbahn (Rippen, Felswand).
        var maxR = 0.0
        var solid = 0
        var samples = 0
        film("air", 1000, 8, before = {
            watchDragon()
            server { srv ->
                val f = fight() ?: return@server
                val d = f.nivaris ?: return@server
                if (!d.flying) return@server
                val c = f.arenaCenter.add(0.0, 0.0, 15.0)
                maxR = maxOf(maxR, kotlin.math.hypot(d.x - c.x, d.z - c.z))
                samples++
                val w = player(srv).entityWorld
                for (dx in intArrayOf(-2, 0, 2)) for (dz in intArrayOf(-2, 0, 2)) for (dy in intArrayOf(0, 2, 4)) {
                    val q = net.minecraft.util.math.BlockPos.ofFloored(d.x + dx, d.y + dy, d.z + dz)
                    if (!w.getBlockState(q).isAir && w.getBlockState(q).isSolidBlock(w, q)) {
                        if (solid++ < 12) log("air hit rel=%d/%d/%d %s pose=%d".format(q.x - f.origin.x, q.y - f.origin.y, q.z - f.origin.z, w.getBlockState(q).block.translationKey, d.pose))
                    }
                }
            }
        })
        log("air: flying samples=$samples maxR=%.1f solidHits=$solid".format(maxR))
    }

    /** Kamera fliegt seitlich neben Kopf und erstem Dorn mit (Haltung der Reiter, Arius, Hindernisse). */
    private fun VerifyKit.rideCam(side: Double, up: Double, back: Double) = server { srv ->
        val f = fight() ?: return@server
        val d = f.nivaris ?: return@server
        val fwd = f.facing(d)
        val s = Vec3d(-fwd.z, 0.0, fwd.x)
        val at = d.entityPos
        val cam = at.add(s.multiply(side)).add(0.0, up, 0.0).subtract(fwd.multiply(back))
        val look = at.add(0.0, 3.6, 0.0).subtract(fwd.multiply(2.0))
        val v = fwd.multiply(7.5)
        Cine.camera(listOf(player(srv)), cam, cam.add(v), look, look.add(v), 6, 52.0, 52.0, null, 0.0)
    }

    /** Nah neben dem Kopf, leicht von vorn: sitzt Arius wirklich auf dem Schädel? */
    private fun VerifyKit.headCam() = server { srv ->
        val f = fight() ?: return@server
        val d = f.nivaris ?: return@server
        val fwd = f.facing(d)
        val s = Vec3d(-fwd.z, 0.0, fwd.x)
        val head = d.entityPos.add(fwd.multiply(6.4)).add(0.0, 2.9, 0.0)
        val cam = head.add(s.multiply(6.0)).add(fwd.multiply(1.6)).add(0.0, 1.7, 0.0)
        val v = fwd.multiply(1.5)
        Cine.camera(listOf(player(srv)), cam, cam.add(v), head, head.add(v), 4, 42.0, 42.0, null, 0.0)
    }

    /** Fährt neben ([top] = false) oder über dem eigenen Reiter mit: Haltung und Beine im Fahrtwind. */
    private fun VerifyKit.riderCam(top: Boolean = false) {
        val at = client { c -> c.player?.getLerpedPos(1f) } ?: return
        server { srv ->
            val f = fight() ?: return@server
            val d = f.nivaris ?: return@server
            val fwd = f.facing(d)
            val side = Vec3d(-fwd.z, 0.0, fwd.x)
            val focus = at.add(0.0, 1.55, 0.0).subtract(fwd.multiply(0.8))
            val cam = if (top) focus.add(0.0, 5.0, 0.0).subtract(fwd.multiply(1.0)) else focus.add(side.multiply(5.0)).add(0.0, 1.0, 0.0)
            val v = fwd.multiply(2.8)
            Cine.camera(listOf(player(srv)), cam, cam.add(v), focus, focus.add(v), 4, 50.0, 50.0, null, 0.0)
        }
    }

    /** Aufeinanderfolgende Bilder der Haltung von der Seite und von oben. */
    private fun VerifyKit.poseBurst(name: String) {
        server { Cine.start(listOf(player(it))) }
        repeat(8) { k ->
            riderCam()
            tick(2)
            shot("pose_${name}_side_$k")
        }
        repeat(4) { k ->
            riderCam(top = true)
            tick(2)
            shot("pose_${name}_top_$k")
        }
        server { Cine.end(listOf(player(it))) }
        tick(2)
    }

    /** Kamera schräg über dem eigenen Reiter: Beine zur Seite, Arme am Dorn, nichts in der Hand. */
    private fun VerifyKit.poseCam() {
        val at = client { c -> c.player?.entityPos } ?: return
        server { srv ->
            val f = fight() ?: return@server
            val d = f.nivaris ?: return@server
            val fwd = f.facing(d)
            val eye = at.add(0.0, 1.2, 0.0)
            val cam = eye.add(0.0, 3.6, 0.0).subtract(fwd.multiply(2.2))
            val v = fwd.multiply(5.0)
            Cine.camera(listOf(player(srv)), cam, cam.add(v), eye, eye.add(v), 4, 62.0, 62.0, null, 0.0)
        }
    }

    /**
     * Füße und Schwingen am Boden, an beiden Landeplätzen (Plateau vor dem Tempel, Horst): Landung, aufgerichtetes
     * Brüllen, Stehen und Liegen, je aus vier niedrigen Blickwinkeln. Bilder `feet_<ort>_<pose>_<winkel>_<n>.png`.
     */
    private fun VerifyKit.feetScene() {
        startStage(2)
        tick(40)
        val places = listOf(
            "plateau" to Vec3d(0.5, 0.0, 2.0),
            "aerie" to Vec3d(dev.henny.hha_arius.arena.ArenaLayout.AERIE.x + 0.5, 0.0, dev.henny.hha_arius.arena.ArenaLayout.AERIE.z + 0.5),
        )
        for ((name, rel) in places) {
            server { srv ->
                val f = fight() ?: return@server
                f.startDirector(emptySequence())
                val spot = f.abs(rel)
                if (f.nivaris == null) f.spawnNivaris(spot, 180f)
                val d = f.nivaris ?: return@server
                d.mode = dev.henny.hha_arius.boss.NivarisMode.NORMAL
                d.flying = false
                d.wingTuck = 0f
                f.place(d, spot)
                f.face(d, spot.add(0.0, 0.0, -10.0))
                d.play(dev.henny.hha_arius.boss.NivarisPose.IDLE)
                player(srv).teleport(f.world, spot.x + 14.0, spot.y + 1.0, spot.z - 8.0, emptySet(), 90f, 0f, false)
                Cine.start(listOf(player(srv)))
            }
            // Der Plateau-Platz bekommt eine dicke Schneedecke (drei Schichten, wie nach langem Sturm), der Horst bleibt
            // wie gebaut: Pfoten müssen in beiden Fällen auf der sichtbaren Oberfläche stehen.
            if (name == "plateau") {
                val spot = server { fight()?.abs(rel) } ?: continue
                val x = kotlin.math.floor(spot.x).toInt()
                val y = kotlin.math.floor(spot.y).toInt()
                val z = kotlin.math.floor(spot.z).toInt()
                for (block in listOf("minecraft:air", "minecraft:snow")) {
                    cmd("fill ${x - 10} $y ${z - 12} ${x + 10} $y ${z + 6} minecraft:snow[layers=3] replace $block")
                }
            }
            settle(240)
            tick(60)
            footBurst(name, "idle", 2)
            // Landung wie im Spiel: aus dem Gleitflug von Süden, Aufsetzen am Platz, danach Liegen.
            server { _ ->
                val f = fight() ?: return@server
                val d = f.nivaris ?: return@server
                d.flying = true
                d.play(dev.henny.hha_arius.boss.NivarisPose.GLIDE)
                f.place(d, f.abs(rel).add(0.0, 7.0, 24.0))
            }
            tick(30)
            server { _ -> fight()?.nivaris?.play(dev.henny.hha_arius.boss.NivarisPose.LAND, 30) }
            for (i in 1..30) {
                server { _ ->
                    val f = fight() ?: return@server
                    val d = f.nivaris ?: return@server
                    val k = i / 30.0
                    val spot = f.abs(rel)
                    val from = spot.add(0.0, 7.0, 24.0)
                    val xz = from.lerp(spot, 1.0 - (1.0 - k) * (1.0 - k))
                    f.place(d, Vec3d(xz.x, from.y + (spot.y - from.y) * (k * k * (3.0 - 2.0 * k)), xz.z))
                    f.face(d, spot.add(0.0, 0.0, -10.0))
                    if (i == 30) d.flying = false
                }
                if (i % 6 == 0) {
                    poseSideCam(rel, 0)
                    shot("feet_${name}_landing_%02d".format(i / 6))
                }
                tick()
            }
            footBurst(name, "landed", 1)
            server { _ -> fight()?.nivaris?.play(dev.henny.hha_arius.boss.NivarisPose.LIE_DOWN, 14) }
            tick(40)
            footBurst(name, "lie", 1)
            server { _ -> fight()?.nivaris?.play(dev.henny.hha_arius.boss.NivarisPose.ROAR) }
            tick(dev.henny.hha_arius.boss.AriusTimings.NIVARIS_WINDUP[dev.henny.hha_arius.boss.NivarisPose.ROAR] + 4)
            footBurst(name, "roar", 1)
            server { _ -> fight()?.nivaris?.play(dev.henny.hha_arius.boss.NivarisPose.IDLE) }
            tick(40)
            footBurst(name, "stand", 1)
            server { srv -> Cine.end(listOf(player(srv))) }
            tick(4)
        }
    }

    /** Niedrige Kamera auf Höhe der Läufe; [angle] 0..3 = links, rechts, schräg vorn, schräg hinten. */
    private fun VerifyKit.poseSideCam(rel: Vec3d, angle: Int) = server { srv ->
        val f = fight() ?: return@server
        val d = f.nivaris ?: return@server
        val fwd = f.facing(d)
        val side = Vec3d(-fwd.z, 0.0, fwd.x)
        val at = d.entityPos.add(fwd.multiply(1.0))
        val cam = when (angle) {
            0 -> at.add(side.multiply(9.5)).add(0.0, 1.6, 0.0)
            1 -> at.add(side.multiply(-9.5)).add(0.0, 1.6, 0.0)
            2 -> at.add(side.multiply(7.0)).add(fwd.multiply(9.0)).add(0.0, 2.2, 0.0)
            3 -> at.add(side.multiply(7.5)).add(fwd.multiply(-10.0)).add(0.0, 3.0, 0.0)
            // 4: nah an der linken Vorderpfote, knapp über dem Schnee.
            else -> at.add(side.multiply(5.2)).add(fwd.multiply(1.5)).add(0.0, 1.1, 0.0)
        }
        val look = if (angle == 4) at.add(side.multiply(1.2)).add(0.0, 0.3, 0.0) else at.add(0.0, 1.6, 0.0)
        Cine.camera(listOf(player(srv)), cam, cam, look, look, 4, 60.0, 60.0, null, 0.0)
    }

    private fun VerifyKit.footBurst(place: String, pose: String, count: Int) {
        for (angle in 0..4) {
            poseSideCam(Vec3d.ZERO, angle)
            tick(3)
            repeat(count) { n ->
                shot("feet_${place}_${pose}_${angle}_$n")
                tick(6)
            }
        }
    }

    /** Auftritt an der Nadel: Bilder und der Schleier von Server und Client. */
    private fun VerifyKit.coilScene() {
        startFull()
        server { fight()?.let { f -> f.startDirector(dev.henny.hha_arius.boss.entrance(f)) } }
        var n = 0
        film("coil", 560, 12, before = {
            if (n++ % 24 == 0) {
                val sv = server { fight()?.nivaris?.let { "veil=%.2f mode=%d pos=%s".format(it.veil, it.mode, it.blockPos.toShortString()) } }
                val cl = client { c -> c.world?.entities?.firstOrNull { it is dev.henny.hha_arius.boss.NivarisEntity }?.let { e -> e as dev.henny.hha_arius.boss.NivarisEntity; "veil=%.2f at=%.2f mode=%d".format(e.veil, e.veilAt(0f), e.mode) } }
                log("coil tick $n server[$sv] client[$cl]")
            }
        })
    }

    private fun VerifyKit.rideScene() {
        startStage(2)
        tick(40)
        server { fight()?.let { f -> f.startDirector(f.scenes.collapse()) } }
        film("ride_intro", 240, 12) { client { c -> c.player?.hasVehicle() != true } }
        film("ride1p", 400, 12, before = { lookAlong() })
        server { Cine.start(listOf(player(it))) }
        var n = 0
        film("ridetop", 96, 12, before = { if (n++ % 4 == 0) poseCam() })
        server { Cine.end(listOf(player(it))) }
        film("ride_end", 1500, 24) { phase() < EirholmFight.Phase.VAULT }
    }

    /**
     * Durchgehende numerische Kontinuitätsprüfung + dichte Standbilder über die gesamte Solvane-Übergangssequenz
     * (Auftritt/Beschwörung → Nadel → Sturzflug → Landung → Rammstoß & Eisdorn-Fang → Flug in den Horst → Fassrolle
     * → Arius-Absprung → Bremslandung), wahlweise mit offenem oder geschlossenem Bergschnitt.
     */
    private fun VerifyKit.continuityScene(splitOpen: Boolean) {
        val tag = if (splitOpen) "open" else "closed"
        startFull()
        server { srv ->
            val f = fight() ?: return@server
            f.startDirector(emptySequence())
            Cine.end(f.audience())
            if (splitOpen) f.scenes.split(animate = false) else f.scenes.restoreSplitInstant()
            val a = f.arius
            if (a != null) {
                f.place(a, f.abs(dev.henny.hha_arius.arena.ArenaLayout.WATCH_SEAT))
                a.yaw = 0f; a.headYaw = 0f; a.bodyYaw = 0f
                a.bladeState = dev.henny.hha_arius.boss.AriusBlade.HELD
                a.sheathed = false
                a.play(dev.henny.hha_arius.boss.AriusPose.IDLE)
            }
            val p = player(srv)
            val land = f.abs(dev.henny.hha_arius.arena.ArenaLayout.LANDING[0])
            p.teleport(f.world, land.x, land.y, land.z, emptySet(), 180f, -4f, false)
            p.onLanding()
        }
        tick(16)
        settle(240)
        server { fight()?.let { f -> f.startDirector(f.scenes.arrival()) } }

        // 5 Pflicht-Kennzahlen über die gesamte Sequenz Tick für Tick:
        var maxSegMove = 0.0
        var maxSegInfo = "none"
        val topMoves = ArrayList<Pair<Double, String>>()
        var segSolidSamples = 0
        var segSolidLogged = 0
        var camSolidTicks = 0
        var camSolidLogged = 0
        var playerBodyTicks = 0
        var playerBodyLogged = 0
        var playerSolidTicks = 0
        var playerSolidLogged = 0
        var camBodyTicks = 0
        var camWingTicks = 0
        var camBodyLogged = 0
        var maxFootSlide = 0.0
        var maxFootInfo = "none"
        val footSlideByLanding = linkedMapOf<Int, Double>()

        var previousPlayer: Vec3d? = null
        var previousVelocity: Vec3d? = null
        var previousPlayerTime = -1L
        val playerMoves = ArrayList<Pair<Int, Double>>()
        val playerVelocityChanges = ArrayList<Pair<Int, Double>>()

        var prevPts: Array<Vec3d>? = null
        var prevRadii: DoubleArray? = null
        var prevDragonId = -1
        var prevMode = -1
        var planted = false
        var landIdx = 0
        var foreAnchor: Vec3d? = null
        var hindAnchor: Vec3d? = null

        var inCarry = false
        var carryStartTick = -1
        var carryFlyTick = -1
        var carryGlideTick = -1
        val jumpLog = ArrayList<Pair<Double, String>>()
        val landLog = ArrayList<String>()
        val carryLog = ArrayList<String>()
        var landTicks = 0
        var prevDPos: Vec3d? = null
        var prevTime = -1L
        var aerieLandInfo = "none"
        var prevSrvU = 0f
        var prevCliU = 0f
        var maxSegMovePerGameTick = 0.0
        var maxSegPerGameTickInfo = "none"
        var multiTickSamples = 0
        var rollStartTick = -1
        var dismountSeenTick = -1
        var aerieNearTick = -1
        var aerieLandedTick = -1
        var wasAriusPerched = false
        val shotsTaken = HashMap<String, Int>()
        fun take(prefix: String): String {
            val n = shotsTaken.getOrDefault(prefix, 0)
            shotsTaken[prefix] = n + 1
            return "${prefix}_%03d".format(n)
        }

        fun distPointToSeg(p: Vec3d, a: Vec3d, b: Vec3d): Double {
            val ab = b.subtract(a)
            val len2 = ab.lengthSquared()
            val t = if (len2 < 1e-8) 0.0 else (p.subtract(a).dotProduct(ab) / len2).coerceIn(0.0, 1.0)
            return p.distanceTo(a.add(ab.multiply(t)))
        }

        fun isSolid(world: net.minecraft.world.World, pos: Vec3d): Pair<Boolean, String> {
            val bp = net.minecraft.util.math.BlockPos.ofFloored(pos)
            val st = world.getBlockState(bp)
            if (st.isAir) return false to ""
            val solid = !st.getCollisionShape(world, bp).isEmpty && st.isSolidBlock(world, bp)
            return solid to st.block.translationKey
        }

        var seqTick = 0
        val maxTicks = 1750
        while (seqTick < maxTicks) {
            val ph = phase()
            if (ph >= EirholmFight.Phase.GLACIER && aerieLandedTick >= 0 && seqTick > aerieLandedTick + 32) break
            // Aktuellen Server-Zustand (Entitäten, Welt, Herkunft) lesen.
            data class SSnap(
                val origin: net.minecraft.util.math.BlockPos,
                val aerie: Vec3d,
                val dId: Int,
                val dMode: Int,
                val dPose: Int,
                val dFlying: Boolean,
                val dRoll: Float,
                val dPos: Vec3d?,
                val pPos: Vec3d,
                val pMounted: Boolean,
                val pInvis: Boolean,
                val aMounted: Boolean,
                val time: Long,
                val srvUncoil: Float,
            )
            val s = server { srv ->
                val f = fight() ?: return@server null
                val d = f.nivaris
                val p = player(srv)
                val a = f.arius
                SSnap(
                    f.origin,
                    f.abs(Vec3d.of(dev.henny.hha_arius.arena.ArenaLayout.AERIE)).add(0.5, 0.0, 0.5),
                    d?.id ?: -1,
                    d?.mode ?: -1,
                    d?.pose ?: -1,
                    d?.flying ?: false,
                    d?.bodyRoll ?: 0f,
                    d?.entityPos,
                    p.entityPos,
                    d != null && p.vehicle === d,
                    p.hasStatusEffect(net.minecraft.entity.effect.StatusEffects.INVISIBILITY),
                    d != null && a?.vehicle === d,
                    f.world.time,
                    d?.uncoil ?: 0f,
                )
            } ?: break

            if (s.aMounted) wasAriusPerched = true
            if (!inCarry && landIdx >= 1 && (s.dPose == dev.henny.hha_arius.boss.NivarisPose.TAKEOFF || s.dFlying)) {
                inCarry = true
                carryStartTick = seqTick
            }
            if (inCarry && carryFlyTick < 0 && s.dFlying) carryFlyTick = seqTick
            if (inCarry && carryGlideTick < 0 && s.dPose == dev.henny.hha_arius.boss.NivarisPose.GLIDE) carryGlideTick = seqTick
            if (inCarry && carryStartTick >= 0 && seqTick - carryStartTick in 16..90 && s.dPos != null && (seqTick - carryStartTick) % 2 == 0) {
                carryLog.add(String.format(java.util.Locale.ROOT, "ct=%d rel=(%.1f,%.1f,%.1f)", seqTick - carryStartTick, s.dPos.x - s.origin.x, s.dPos.y - s.origin.y, s.dPos.z - s.origin.z))
            }
            if (inCarry && rollStartTick < 0 && kotlin.math.abs(s.dRoll) > 0.08f) rollStartTick = seqTick
            if (inCarry && wasAriusPerched && !s.aMounted && dismountSeenTick < 0) dismountSeenTick = seqTick
            if (inCarry && aerieNearTick < 0 && s.dPos != null && s.dPos.distanceTo(s.aerie) < 55.0) aerieNearTick = seqTick
            if (aerieLandedTick >= 0 && seqTick == aerieLandedTick + 6) {
                aerieLandInfo = server { srv ->
                    val f = fight() ?: return@server "no fight"
                    val p = player(srv)
                    var nearest = 99.0
                    val bp = net.minecraft.util.math.BlockPos.ofFloored(p.entityPos)
                    for (dx in -4..4) for (dz in -4..4) for (dy in 0..2) {
                        val q = bp.add(dx, dy, dz)
                        if (!f.world.getBlockState(q).getCollisionShape(f.world, q).isEmpty) {
                            nearest = minOf(nearest, kotlin.math.hypot(q.x + 0.5 - p.x, q.z + 0.5 - p.z))
                        }
                    }
                    "rel=${fmt(p.entityPos.subtract(f.origin.x.toDouble(), f.origin.y.toDouble(), f.origin.z.toDouble()))} nearestObstacleXZ=%.2f".format(nearest)
                }
            }
            if (inCarry && aerieLandedTick < 0 && !s.dFlying && s.dPos != null && s.dPos.distanceTo(s.aerie) < 6.0) aerieLandedTick = seqTick

            val shotName = if (seqTick % 4 == 0) take(if (inCarry) "${tag}_carry" else "${tag}_reveal") else null

            // Render and read one frame on the client thread. A normal render can run between
            // separate client calls and replace DragonHits with a different partial tick.
            data class Rendered(
                val player: Vec3d?, val camera: Vec3d, val uncoil: Float,
                val body: Pair<Array<Vec3d>, DoubleArray>?,
            )
            val rendered = client { c ->
                c.gameRenderer.render(net.fabricmc.fabric.mixin.client.gametest.screenshot.DeltaTrackerDefaultValueAccessor.create(1f), true)
                val player = c.player?.let { p ->
                    dev.henny.hha_arius.client.fx.RideClient.carryFeet(p.id, 1f) ?: p.getLerpedPos(1f)
                }
                val dragon = c.world?.getEntityById(s.dId) as? dev.henny.hha_arius.boss.NivarisEntity
                val points = dev.henny.hha_arius.client.fx.DragonHits.points(s.dId)?.copyOf()
                val radii = dev.henny.hha_arius.client.fx.DragonHits.radii(s.dId)?.copyOf()
                val body = if (points != null && radii != null) points to radii else null
                if (shotName != null) {
                    val file = java.io.File(out, "$shotName.png")
                    net.minecraft.client.util.ScreenshotRecorder.takeScreenshot(c.framebuffer) { img ->
                        img.use { it.writeTo(file) }
                    }
                }
                Rendered(player, c.gameRenderer.camera.cameraPos, dragon?.uncoilAt(1f) ?: 0f, body)
            }
            val playerRenderPos = rendered.player
            val visiblePlayer = playerRenderPos?.takeUnless { s.pInvis }
            if (visiblePlayer != null && s.time > previousPlayerTime) {
                previousPlayer?.let { previous ->
                    val elapsed = s.time - previousPlayerTime
                    val velocity = visiblePlayer.subtract(previous).multiply(1.0 / elapsed)
                    playerMoves.add(seqTick to velocity.length())
                    previousVelocity?.let {
                        playerVelocityChanges.add(seqTick to velocity.subtract(it).length())
                    }
                    previousVelocity = velocity
                }
                previousPlayer = visiblePlayer
                previousPlayerTime = s.time
            } else if (visiblePlayer == null) {
                previousPlayer = null
                previousVelocity = null
            }

            val camPos = rendered.camera
            val cliUNow = rendered.uncoil
            val bodyData = rendered.body
            if (shotName != null) ctx.waitTick() else tick()

            // (3) Kamera in soliden Blöcken prüfen (auf Server-Welt, die garantiert geladen ist).
            server { srv ->
                val f = fight() ?: return@server
                val w = f.world
                val (camHit, camBlk) = isSolid(w, camPos)
                if (camHit) {
                    camSolidTicks++
                    if (camSolidLogged++ < 20) {
                        log("[$tag] CAM_SOLID t=$seqTick rel=${fmt(camPos.subtract(s.origin.x.toDouble(), s.origin.y.toDouble(), s.origin.z.toDouble()))} blk=$camBlk")
                    }
                }

                // (4b) Spieler in festen Blöcken (Füße knapp über der Sohle, Brust, Kopf), solange er nicht reitet.
                if (!s.pMounted && !s.pInvis) {
                    val hit = arrayOf(0.15, 0.9, 1.6).map { isSolid(w, (playerRenderPos ?: s.pPos).add(0.0, it, 0.0)) }.firstOrNull { it.first }
                    if (hit != null) {
                        playerSolidTicks++
                        if (playerSolidLogged++ < 20) log("[$tag] PLAYER_SOLID t=$seqTick p=${fmt(s.pPos.subtract(s.origin.x.toDouble(), s.origin.y.toDouble(), s.origin.z.toDouble()))} blk=${hit.second}")
                    }
                }

                if (bodyData != null) {
                    val (pts, rad) = bodyData
                    // (1) Größte Tick-Bewegung jedes Glieds 0..40 (Kopf bis Schwanzspitze) bei gleichem Drachen.
                    if (prevPts != null && prevRadii != null && prevDragonId == s.dId) {
                        // Diagnose: ganzes Bewegungsprofil Kopf bis Schwanz in Ticks mit einem Sprung > 3 Blöcke.
                        val moves = pts.indices.map { pts[it].distanceTo(prevPts!![it]) }
                        // Der Test-Client ist langsam; holt der Server Ticks nach, liegen zwischen zwei Proben mehrere Spielticks.
                        val gameTicks = if (prevTime >= 0) (s.time - prevTime).coerceAtLeast(1L) else 1L
                        if (gameTicks > 1) multiTickSamples++
                        val perTick = moves.max() / gameTicks
                        if (perTick > maxSegMovePerGameTick) {
                            maxSegMovePerGameTick = perTick
                            maxSegPerGameTickInfo = "t=$seqTick gameTicks=$gameTicks raw=%.2f mode=${s.dMode} pose=${s.dPose}".format(moves.max())
                        }
                        if (moves.max() > 2.5) {
                            val ent = if (s.dPos != null && prevDPos != null) s.dPos.distanceTo(prevDPos) else -1.0
                            val ct = if (carryStartTick >= 0) seqTick - carryStartTick else -1
                            val cliU = cliUNow
                            val uInfo = if (s.dMode == dev.henny.hha_arius.boss.NivarisMode.UNCOIL) String.format(java.util.Locale.ROOT,
                                " dU(srv)=%.2f dU(cli)=%.2f blocks head-vs-path=%.2f prevHead-vs-prevPath=%.2f", (s.srvUncoil - prevSrvU) * EntrancePath.LENGTH, (cliU - prevCliU) * EntrancePath.LENGTH,
                                pts[0].distanceTo(EntrancePath.at(cliU * EntrancePath.LENGTH).add(s.origin.x.toDouble(), s.origin.y.toDouble(), s.origin.z.toDouble())),
                                prevPts!![0].distanceTo(EntrancePath.at(prevCliU * EntrancePath.LENGTH).add(s.origin.x.toDouble(), s.origin.y.toDouble(), s.origin.z.toDouble()))) else ""
                            val segInfo = intArrayOf(16, 18, 20, 24, 32, 40).joinToString(" ") { i -> "s$i:${fmt(prevPts!![i])}->${fmt(pts[i])}" }
                            jumpLog.add(moves.max() to ("t=$seqTick ct=$ct gameTicks=$gameTicks$uInfo [$segInfo] mode=${s.dMode} pose=${s.dPose} fly=${s.dFlying} max=" +
                                String.format(java.util.Locale.ROOT, "%.2f entityMove=%.2f moves=", moves.max(), ent) +
                                moves.joinToString(" ") { String.format(java.util.Locale.ROOT, "%.1f", it) }))
                        }
                        for (i in pts.indices) {
                            val seg = i.coerceAtMost(rad.lastIndex)
                            if (rad[seg] <= 0.0 || prevRadii!![seg] <= 0.0) continue
                            val dMove = pts[i].distanceTo(prevPts!![i])
                            if (dMove > maxSegMove) {
                                maxSegMove = dMove
                                maxSegInfo = "t=$seqTick seg=$i mode=$prevMode->${s.dMode} pose=${s.dPose} fly=${s.dFlying} from=${fmt(prevPts!![i])} to=${fmt(pts[i])}"
                            }
                            if (dMove > 2.2) {
                                topMoves.add(dMove to "t=$seqTick seg=$i mode=$prevMode->${s.dMode} pose=${s.dPose} move=%.2f".format(dMove))
                            }
                        }
                    }

                    // (2) Glied-Proben in soliden Blöcken (alle sichtbaren Glieder + Mittelpunkte).
                    for (i in 0 until NivarisShape.SEGMENTS) {
                        if (rad[i] <= 0.0) continue
                        val a0 = pts[i]
                        val b0 = pts[i + 1]
                        for (q in arrayOf(a0, a0.lerp(b0, 0.5))) {
                            val (hit, blk) = isSolid(w, q)
                            if (hit) {
                                segSolidSamples++
                                if (segSolidLogged++ < 30) {
                                    log("[$tag] SEG_SOLID t=$seqTick seg=$i mode=${s.dMode} pose=${s.dPose} rel=${fmt(q.subtract(s.origin.x.toDouble(), s.origin.y.toDouble(), s.origin.z.toDouble()))} blk=$blk")
                                }
                            }
                        }
                    }

                    // (4) Spieler-Überschneidung mit Solvanes Körper (nur wenn Spieler sichtbar und nicht auf Dorn aufgesessen).
                    if (!s.pInvis && !s.pMounted) {
                        val probes = arrayOf(
                            (playerRenderPos ?: s.pPos).add(0.0, 0.25, 0.0),
                            (playerRenderPos ?: s.pPos).add(0.0, 0.9, 0.0),
                            (playerRenderPos ?: s.pPos).add(0.0, 1.55, 0.0),
                        )
                        var hitBody = false
                        var hitDetail = ""
                        outer@ for (i in 0 until NivarisShape.SEGMENTS) {
                            if (rad[i] <= 0.0) continue
                            val bodyR = NivarisShape.taper(i) * 6.0 * NivarisShape.SCALE / 16.0
                            val thresh = bodyR + 0.25
                            for (pr in probes) {
                                val dist = distPointToSeg(pr, pts[i], pts[i + 1])
                                if (dist < thresh) {
                                    hitBody = true
                                    hitDetail = "seg=$i dist=%.2f<%.2f mode=${s.dMode} pose=${s.dPose} p=${fmt(s.pPos)} s=${fmt(pts[i])}".format(dist, thresh)
                                    break@outer
                                }
                            }
                        }
                        if (hitBody) {
                            playerBodyTicks++
                            if (playerBodyLogged++ < 25) log("[$tag] PLAYER_BODY t=$seqTick $hitDetail")
                        }
                    }

                    // (3b) Kamera im Körper oder in den Schwingen (Blockkollision allein sieht das nicht).
                    if (s.dMode >= 0) {
                        var inBody = ""
                        for (i in 0 until NivarisShape.SEGMENTS) {
                            if (rad[i] <= 0.0) continue
                            val bodyR = NivarisShape.taper(i) * 6.0 * NivarisShape.SCALE / 16.0
                            val dist = distPointToSeg(camPos, pts[i], pts[i + 1])
                            if (dist < bodyR + 0.35) { inBody = "seg=$i dist=%.2f".format(dist); break }
                        }
                        // Schwingen sitzen an Glied 2 und reichen angelegt etwa 5 Blöcke, gespannt deutlich weiter.
                        val wingRoot = pts[NivarisShape.WING_GLIED]
                        val nearWing = rad[NivarisShape.WING_GLIED] > 0.0 && camPos.distanceTo(wingRoot) < 5.0
                        if (inBody.isNotEmpty()) camBodyTicks++
                        if (nearWing) camWingTicks++
                        if ((inBody.isNotEmpty() || nearWing) && camBodyLogged++ < 20) {
                            log("[$tag] CAM_BODY t=$seqTick mode=${s.dMode} $inBody wingDist=%.2f".format(camPos.distanceTo(wingRoot)))
                        }
                    }

                    // (5) Größtes Fußrutschen nach dem Aufsetzen (vorn = FORE_GLIED, hinten = HIND_GLIED).
                    val grounded = s.dMode == dev.henny.hha_arius.boss.NivarisMode.NORMAL && !s.dFlying && rad[NivarisShape.FORE_GLIED] > 0.0
                    if (grounded) {
                        val fPos = pts[NivarisShape.FORE_GLIED]
                        val hPos = pts[NivarisShape.HIND_GLIED]
                        if (!planted) {
                            planted = true
                            landIdx++
                            foreAnchor = fPos
                            hindAnchor = hPos
                        } else {
                            val fs = hypot(fPos.x - foreAnchor!!.x, fPos.z - foreAnchor!!.z)
                            val hs = hypot(hPos.x - hindAnchor!!.x, hPos.z - hindAnchor!!.z)
                            val m = maxOf(fs, hs)
                            footSlideByLanding[landIdx] = maxOf(footSlideByLanding.getOrDefault(landIdx, 0.0), m)
                            if (landTicks++ < 40 && landTicks % 2 == 1) landLog.add(String.format(java.util.Locale.ROOT, "land#%d t=%d hind=(%.2f,%.2f) fore=%.2f tip=%.2f", landIdx, seqTick, hPos.x - hindAnchor!!.x, hPos.z - hindAnchor!!.z, fs, pts[NivarisShape.SEGMENTS].distanceTo(prevPts?.get(NivarisShape.SEGMENTS) ?: pts[NivarisShape.SEGMENTS])))
                            if (m > maxFootSlide) {
                                maxFootSlide = m
                                maxFootInfo = "land#$landIdx t=$seqTick fore=%.3f hind=%.3f pose=${s.dPose}".format(fs, hs)
                            }
                        }
                    } else {
                        planted = false
                        landTicks = 0
                    }

                    prevPts = pts
                    prevDPos = s.dPos
                    prevTime = s.time
                    prevSrvU = s.srvUncoil
                    prevCliU = cliUNow
                    prevRadii = rad
                    prevDragonId = s.dId
                    prevMode = s.dMode
                }
            }
            seqTick++
        }

        val summary = buildString {
            appendLine("=== CONTINUITY REPORT (split=$tag, ticks=$seqTick) ===")
            appendLine("1. max_segment_move_per_tick = %.3f blocks (%s)".format(maxSegMove, maxSegInfo))
            appendLine("1b. max_segment_move_per_game_tick = %.3f blocks (%s); samples spanning >1 game tick: $multiTickSamples".format(maxSegMovePerGameTick, maxSegPerGameTickInfo))
            appendLine("2. segment_samples_in_solid = $segSolidSamples")
            appendLine("3. camera_ticks_in_solid = $camSolidTicks")
            appendLine("3b. camera_ticks_in_body = $camBodyTicks, camera_ticks_at_wing_root(<5) = $camWingTicks")
            appendLine("4. player_ticks_intersecting_body = $playerBodyTicks")
            appendLine("4b. player_ticks_in_solid = $playerSolidTicks")
            appendLine("5. max_foot_slide_planted = %.3f blocks (%s)".format(maxFootSlide, maxFootInfo))
            appendLine("   By landing: " + footSlideByLanding.entries.joinToString { (landing, slide) -> "#%d=%.3f".format(landing, slide) })
            fun peaks(samples: List<Pair<Int, Double>>, from: Int, until: Int): String =
                samples.filter { it.first in from..until }.maxByOrNull { it.second }
                    ?.let { "%.3f at t=%d".format(java.util.Locale.ROOT, it.second, it.first) } ?: "no samples"
            appendLine("6. rendered_player_max_move = " + peaks(playerMoves, 0, seqTick) + " blocks/tick")
            appendLine("6b. rendered_player_max_velocity_change = " + peaks(playerVelocityChanges, 0, seqTick) + " blocks/tick?")
            val beats = listOf(
                Triple("hit", carryStartTick + 24, carryStartTick + 40),
                Triple("catch", carryStartTick + 65, carryStartTick + 87),
                Triple("release", rollStartTick, rollStartTick + 22),
                Triple("player landing", rollStartTick + 36, rollStartTick + 57),
            )
            for ((beat, from, until) in beats) {
                appendLine("  $beat: move=${peaks(playerMoves, from, until)}, dv=${peaks(playerVelocityChanges, from, until)}")
            }
            if (topMoves.isNotEmpty()) {
                appendLine("Top moves > 2.2 blocks:")
                topMoves.sortedByDescending { it.first }.take(10).forEach { appendLine("  ${it.second}") }
            }
            appendLine("Player after aerie landing: $aerieLandInfo")
            appendLine("Carry: start=$carryStartTick fly=$carryFlyTick glide=$carryGlideTick roll=$rollStartTick dismount=$dismountSeenTick aerieNear=$aerieNearTick aerieLanded=$aerieLandedTick")
            if (jumpLog.isNotEmpty()) {
                appendLine("Ticks over 2.5 blocks: ${jumpLog.size}; worst profiles (segment moves 0..40):")
                jumpLog.sortedByDescending { it.first }.take(8).forEach { appendLine("  ${it.second}") }
                appendLine("  first over 2.5: " + jumpLog.minByOrNull { it.second.substringAfter("t=").substringBefore(' ').toInt() }?.second?.substringBefore(" moves="))
                appendLine("  last over 2.5: " + jumpLog.maxByOrNull { it.second.substringAfter("t=").substringBefore(' ').toInt() }?.second?.substringBefore(" moves="))
            }
            appendLine("Landing hind offsets (first 40 grounded ticks of each landing):")
            landLog.forEach { appendLine("  $it") }
            appendLine("Carry entity path: " + carryLog.joinToString(" "))
            appendLine("Frames captured: $shotsTaken")
        }
        log(summary)
        java.io.File(out, "continuity_$tag.txt").writeText(summary)
    }
}
