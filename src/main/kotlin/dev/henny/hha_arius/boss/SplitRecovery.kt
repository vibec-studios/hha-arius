package dev.henny.hha_arius.boss

import com.google.gson.Gson
import com.mojang.serialization.Codec
import dev.henny.hha_arius.HhaArius
import dev.henny.hha_arius.arena.ArenaDimension
import dev.henny.hha_arius.arena.ArenaLayout
import dev.henny.hha_arius.arena.ColumnPlan
import dev.henny.hha_arius.arena.FarColumns
import dev.henny.hha_arius.arena.FarPlan
import dev.henny.hha_arius.arena.HighlandView
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents
import net.minecraft.block.Block
import net.minecraft.block.BlockState
import net.minecraft.block.Blocks
import net.minecraft.datafixer.DataFixTypes
import net.minecraft.nbt.NbtCompound
import net.minecraft.nbt.NbtHelper
import net.minecraft.nbt.NbtIo
import net.minecraft.nbt.NbtList
import net.minecraft.nbt.NbtSizeTracker
import net.minecraft.registry.RegistryKeys
import net.minecraft.server.MinecraftServer
import net.minecraft.server.world.ServerWorld
import net.minecraft.util.math.BlockPos
import net.minecraft.world.PersistentState
import net.minecraft.world.PersistentStateType
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.abs
import kotlin.math.floor

/**
 * Absturzsichere Wiederherstellung des Berg- und Gipfelarena-Schnitts (1.13.0, Paket C):
 * Bevor der Schnitt Blöcke entfernt, werden die exakten Originalzustände kompakt (Palette + GZIP + Base64) im
 * Weltzustand gespeichert. Bricht der Server mitten in der Szene ab oder startet neu, stellt [recoverAll] beim
 * Serverstart (und [ensureClean] vor einer neuen Begegnung) jeden einzelnen Block exakt wieder her — mit deterministischem
 * [FarColumns]-Rückfall, falls der Absturz sogar vor dem Sichern geschah.
 */
object SplitRecovery {

    class Entry(
        var slot: Int = 0,
        var z0: Int = 0,
        var z1: Int = 0,
        /** GZIP-komprimierte binäre Palette + (relX, relY, relZ, stateIdx), Base64-kodiert. */
        var payload: String = "",
    )

    class Data(var active: MutableMap<String, Entry> = HashMap())

    class State(var data: Data = Data()) : PersistentState() {
        fun entries(): MutableMap<String, Entry> {
            @Suppress("SENSELESS_COMPARISON")
            if (data.active == null) data.active = HashMap()
            return data.active
        }
    }

    private val GSON = Gson()

    /** NBT strings are limited to 65,535 encoded bytes, while a full mountain snapshot needs several hundred KB. */
    private const val NBT_CHUNK = 32_000

    private val CODEC: Codec<State> = Codec.STRING.listOf().xmap(
        { parts -> State(runCatching { GSON.fromJson(parts.joinToString(""), Data::class.java) }.getOrNull() ?: Data()) },
        { state -> GSON.toJson(state.data).chunked(NBT_CHUNK) },
    )
    private val TYPE = PersistentStateType("hha_arius_split_recovery", { State() }, CODEC, DataFixTypes.SAVED_DATA_COMMAND_STORAGE)

    private var initialized = false

    fun init() {
        if (initialized) return
        initialized = true
        ServerLifecycleEvents.SERVER_STARTED.register { server -> recoverAll(server) }
    }

    private fun state(server: MinecraftServer): State = server.overworld.persistentStateManager.getOrCreate(TYPE)

    /** Sichert alle zu spaltenden Originalblöcke dauerhaft auf Platte (bevor der erste Block entfernt wird). */
    fun saveSnapshot(world: ServerWorld, slot: Int, z0: Int, z1: Int, originals: List<Pair<BlockPos, BlockState>>) {
        val server = world.server ?: return
        val origin = ArenaLayout.origin(slot)
        val encoded = encode(origin, originals)
        val st = state(server)
        st.entries()[slot.toString()] = Entry(slot, z0, z1, encoded)
        st.markDirty()
        // Sofort auf die Platte schreiben, damit selbst ein harter Prozessabbruch mitten in der Szene das Backup behält.
        runCatching { server.overworld.persistentStateManager.save() }
    }

    /** Markiert den Slot als wiederhergestellt und löscht das gespeicherte Backup. */
    fun clearSnapshot(server: MinecraftServer, slot: Int) {
        val st = state(server)
        if (st.entries().remove(slot.toString()) != null) {
            st.markDirty()
        }
    }

    /** Liegt für [slot] noch ein offenes Schnitt-Backup auf der Platte? */
    fun hasSnapshot(server: MinecraftServer, slot: Int): Boolean =
        slot.toString() in state(server).entries()

    /** Prüft beim Serverstart alle offenen Schnitt-Backups und stellt jeden betroffenen Slot lückenlos wieder her. */
    fun recoverAll(server: MinecraftServer): Int {
        val st = state(server)
        if (st.entries().isEmpty()) return 0
        val world = ArenaDimension.world(server) ?: return 0
        var total = 0
        for (key in st.entries().keys.toList()) {
            val entry = st.entries()[key] ?: continue
            total += restoreEntry(world, entry)
            st.entries().remove(key)
        }
        st.markDirty()
        if (total > 0) HhaArius.LOGGER.info("SplitRecovery: restored {} blocks after restart", total)
        return total
    }

    /** Stellt einen bestimmten Slot sicher her, falls noch ein offenes Schnitt-Backup existiert. */
    fun ensureClean(server: MinecraftServer, slot: Int): Int {
        val st = state(server)
        val entry = st.entries()[slot.toString()] ?: return 0
        val world = ArenaDimension.world(server) ?: return 0
        val count = restoreEntry(world, entry)
        st.entries().remove(slot.toString())
        st.markDirty()
        return count
    }

    private fun restoreEntry(world: ServerWorld, entry: Entry): Int {
        val origin = ArenaLayout.origin(entry.slot)
        val decoded = if (entry.payload.isNotEmpty()) decode(world, origin, entry.payload) else emptyList()
        var restored = 0
        if (decoded.isNotEmpty()) {
            val touchedChunks = HashSet<Long>()
            for ((pos, state) in decoded) {
                if (world.getBlockState(pos) != state) {
                    world.setBlockState(pos, state, ArenaEdits.FLAGS)
                    restored++
                }
                val ck = ((pos.x shr 4).toLong() shl 32) or ((pos.z shr 4).toLong() and 0xFFFFFFFFL)
                if (touchedChunks.add(ck)) HighlandView.changed(world, pos.x, pos.z)
            }
            return restored
        }
        // Deterministischer Rückfall: gesamte Schnitt-Zone aus dem Bauplan (FarColumns) neu schreiben.
        val plan = ColumnPlan()
        val pos = BlockPos.Mutable()
        val cutX = floor(ArenaLayout.CUT_X).toInt()
        val z0 = entry.z0.coerceIn(FarPlan.Z_MIN, FarPlan.Z_MAX)
        val z1 = entry.z1.coerceIn(FarPlan.Z_MIN, FarPlan.Z_MAX)
        val touchedChunks = HashSet<Long>()
        for (z in z0..z1) {
            for (dx in -10..10) {
                val x = cutX + dx
                if (x !in FarPlan.X_MIN..FarPlan.X_MAX || FarPlan.inCore(x, z)) continue
                plan.reset()
                FarColumns.plan(x, z, plan)
                for (y in 0..plan.hi) {
                    val id = plan.get(y)
                    if (id == ColumnPlan.KEEP) continue
                    val target = FarPlan.state(id)
                    pos.set(origin.x + x, origin.y + y, origin.z + z)
                    if (world.getBlockState(pos) != target) {
                        world.setBlockState(pos, target, ArenaEdits.FLAGS)
                        restored++
                    }
                }
                val ck = (((origin.x + x) shr 4).toLong() shl 32) or (((origin.z + z) shr 4).toLong() and 0xFFFFFFFFL)
                if (touchedChunks.add(ck)) HighlandView.changed(world, origin.x + x, origin.z + z)
            }
        }
        return restored
    }

    private fun encode(origin: BlockPos, originals: List<Pair<BlockPos, BlockState>>): String {
        val palette = ArrayList<BlockState>()
        val index = HashMap<BlockState, Int>()
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gz ->
            DataOutputStream(gz).use { out ->
                // Palette aufbauen
                for ((_, s) in originals) index.getOrPut(s) { palette.add(s); palette.size - 1 }
                val root = NbtCompound()
                val palList = NbtList()
                for (s in palette) palList.add(NbtHelper.fromBlockState(s))
                root.put("palette", palList)
                NbtIo.writeCompound(root, out)
                out.writeInt(originals.size)
                for ((pos, s) in originals) {
                    out.writeShort(pos.x - origin.x)
                    out.writeShort(pos.y - origin.y)
                    out.writeShort(pos.z - origin.z)
                    out.writeShort(index.getValue(s))
                }
            }
        }
        return Base64.getEncoder().encodeToString(baos.toByteArray())
    }

    private fun decode(world: ServerWorld, origin: BlockPos, payload: String): List<Pair<BlockPos, BlockState>> =
        runCatching {
            val raw = Base64.getDecoder().decode(payload)
            val lookup = world.createCommandRegistryWrapper(RegistryKeys.BLOCK)
            GZIPInputStream(ByteArrayInputStream(raw)).use { gz ->
                DataInputStream(gz).use { inp ->
                    val root = NbtIo.readCompound(inp, NbtSizeTracker.ofUnlimitedBytes())
                    val palList = root.getListOrEmpty("palette")
                    val palette = ArrayList<BlockState>(palList.size)
                    for (i in 0 until palList.size) {
                        val c = palList.getCompound(i).orElse(null)
                        palette.add(if (c != null) NbtHelper.toBlockState(lookup, c) else Blocks.AIR.defaultState)
                    }
                    val count = inp.readInt().coerceIn(0, 500_000)
                    val out = ArrayList<Pair<BlockPos, BlockState>>(count)
                    for (i in 0 until count) {
                        val rx = inp.readShort().toInt()
                        val ry = inp.readShort().toInt()
                        val rz = inp.readShort().toInt()
                        val idx = inp.readUnsignedShort()
                        val st = palette.getOrElse(idx) { Blocks.AIR.defaultState }
                        out.add(BlockPos(origin.x + rx, origin.y + ry, origin.z + rz) to st)
                    }
                    out
                }
            }
        }.getOrElse { e ->
            HhaArius.LOGGER.warn("SplitRecovery decode failed, falling back to FarColumns: {}", e.toString())
            emptyList()
        }

    /** Hilfsfunktion für die Schnittbreite: V-förmig, unten ~3 Blöcke, oben bis ~10 Blöcke breit über die Gipfelarena. */
    fun cutHalfWidth(relY: Int): Double = 1.65 + relY / 46.0

    /**
     * Gehört der Block zum Schnitt? Massiv, Gipfelarena, Mauer und Krone werden im breiten V gespalten. Durch das Eishorn
     * läuft der Spalt seit 1.15.16 als Keil (Spieler: „unten, wo Solvane sitzt, soll viel gespalten sein, je höher desto
     * weniger“): am Hornfuß 7 Blöcke breit, zur Spitze hin bis auf eine Blockspalte verjüngt, die Nadelspitze selbst bleibt
     * ganz. Der Keil liegt mittig auf der Hornachse, damit beide Hälften gleich dick bleiben (Solvane windet sich im
     * Auftritt weiter um das Horn), und reicht unter dem Horn senkrecht in den Berg: Die Hälften stehen auf ihrem eigenen
     * Fels statt auf einem quer über den Spalt liegenden Sockel (bis 1.15.15 sah man dort eine dunkle Brücke im Spalt).
     */
    fun inCutPlane(relX: Int, relY: Int, relZ: Int): Boolean {
        val offset = abs(relX + 0.5 - ArenaLayout.CUT_X)
        if (offset > cutHalfWidth(relY)) return false
        if (!inHorn(relX, relY, relZ)) return true
        return abs(relX + 0.5 - HORN_AXIS) <= hornHalfWidth(relY)
    }

    /** Senkrechte Achse des Horns (Blockmitte der Hornspalte x = SPIRE.x). */
    private val HORN_AXIS = ArenaLayout.SPIRE.x + 0.5

    /** Halbe Breite des Keils am Hornfuß (|x| <= 3: 7 Blöcke) und Krümmung der Verjüngung nach oben. */
    private const val HORN_GAP_BASE = 3.0
    private const val HORN_GAP_CURVE = 2.0

    /** Die obersten Blöcke der Nadel bleiben ganz: Dort ist das Horn nur noch 1–3 Blöcke dünn. */
    private const val HORN_TIP_KEEP = 9

    /**
     * Halbe Keilbreite im Horn auf Höhe [relY], gemessen ab der Hornachse: 3,5 am Fuß (Gipfelarena), dann mit wachsender
     * Höhe immer schmaler bis 0,5 (eine Blockspalte); in den obersten [HORN_TIP_KEEP] Blöcken < 0, also kein Schnitt.
     * Proben über der Hornmitte (Horn 13 / 11 / 9 / 7 / 5 / 3 Blöcke breit auf +0 / +6 / +12 / +18 / +30 / +36):
     * Spalt 7 / 5 / 5 / 3 / 1 / 1.
     */
    fun hornHalfWidth(relY: Int): Double {
        if (relY > ArenaLayout.SPIRE_TOP - HORN_TIP_KEEP) return -1.0
        val floor = FarPlan.SHOULDER_Y.toInt()
        val k = ((relY - floor).toDouble() / (ArenaLayout.SPIRE_TOP - floor)).coerceIn(0.0, 1.0)
        return 0.5 + HORN_GAP_BASE * Math.pow(1.0 - k, HORN_GAP_CURVE)
    }

    /**
     * Gemeinsamer Takt der Bergspaltung (Server-Scheiben und Client-Klinge, seit 1.15.16): Anteil der Schnittlänge
     * (0 = Nordfuß, 1 = Südfuß), den die Klinge nach dem Zeitanteil [s] durchtrennt hat. Kurzes Anbeißen am Fuß, dann ein
     * gleichmäßig kräftiger Aufstieg über die Nordflanke, dieselbe Fahrt über Gipfelarena und Horn (Mitte ≈ 0,5) und
     * ein rascher Ausklang über den (von der Kamera abgewandten) Südhang. Monoton, ohne Knick (stückweise Hermite).
     */
    fun cleaveProgress(s: Double): Double {
        val x = s.coerceIn(0.0, 1.0)
        var i = 0
        while (i < PACE_S.size - 2 && x > PACE_S[i + 1]) i++
        val h = PACE_S[i + 1] - PACE_S[i]
        val t = (x - PACE_S[i]) / h
        val t2 = t * t
        val t3 = t2 * t
        return (2 * t3 - 3 * t2 + 1) * PACE_U[i] + (t3 - 2 * t2 + t) * h * PACE_M[i] +
            (-2 * t3 + 3 * t2) * PACE_U[i + 1] + (t3 - t2) * h * PACE_M[i + 1]
    }

    private val PACE_S = doubleArrayOf(0.0, 0.14, 0.62, 0.84, 1.0)
    private val PACE_U = doubleArrayOf(0.0, 0.035, 0.40, 0.60, 1.0)
    /** Steigungen je Stützstelle (Fritsch–Carlson-verträglich, also monoton): Anlauf aus der Ruhe, Ausklang zügig. */
    private val PACE_M = doubleArrayOf(0.0, 0.45, 0.80, 1.20, 3.4)

    /**
     * Spalte, über der das Horn über den Boden der Gipfelarena ragt, von ganz unten bis knapp über die Hornspitze: Darin
     * gilt der schmale Keil, damit jede Hornhälfte bis in den Berg hinab auf eigenem Fels steht.
     */
    private fun inHorn(relX: Int, relY: Int, relZ: Int): Boolean {
        val top = FarPlan.spireTop(relX, relZ)
        return top != Int.MIN_VALUE && top >= FarPlan.SHOULDER_Y.toInt() && relY <= top + 4
    }
}
