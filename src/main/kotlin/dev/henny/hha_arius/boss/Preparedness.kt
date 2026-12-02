package dev.henny.hha_arius.boss

import net.minecraft.component.DataComponentTypes
import net.minecraft.entity.effect.StatusEffect
import net.minecraft.entity.effect.StatusEffectCategory
import net.minecraft.item.ItemStack
import net.minecraft.item.Items
import net.minecraft.registry.entry.RegistryEntry
import net.minecraft.server.network.ServerPlayerEntity

/**
 * Seit 1.16.0: Arius liest die Vorräte seiner Gegner (Crix: „mit Stacks Goldäpfeln, Stärke II und Tempo poppt er trotzdem
 * mein Totem“). Gezählt werden Goldäpfel (verzauberte ×4) und **verschiedene** positive Trankwirkungen aus Tränken,
 * Wurf- und Verweiltränken im Inventar (auch in Shulkerkisten und Bündeln) sowie bereits aktive Trankwirkungen.
 *
 * * Leicht ausgerüstet (keine Tränke, wenige Goldäpfel; Perlen, Windkugeln, Goldkarotten): deutlich weniger Schaden.
 * * Dazwischen (z. B. Stacks Goldäpfel plus Stärke und Tempo): etwas weniger als bisher.
 * * Voll ausgerüstet (mindestens [GAPPLES] Goldäpfel UND [POTIONS] verschiedene Tränke): mehr Schaden.
 *
 * Gilt nur für Arius' eigene Treffer, Solvane bleibt unverändert. Je Kampf zählt der höchste je gesehene Vorrat, damit
 * Essen und Trinken während des Kampfes den Schaden nicht senkt.
 */
object Preparedness {

    const val GAPPLES = 40
    const val POTIONS = 5

    const val LIGHT = 0.70f
    const val MIDDLE_MAX = 0.92f
    const val HEAVY = 1.20f

    /** Vorrat eines Spielers: Goldäpfel (verzaubert ×4) und Zahl verschiedener positiver Trankwirkungen. */
    data class Kit(val gapples: Int, val potions: Int)

    fun scan(player: ServerPlayerEntity): Kit {
        var gapples = 0
        val effects = HashSet<RegistryEntry<StatusEffect>>()
        fun take(stack: ItemStack, depth: Int) {
            if (stack.isEmpty) return
            when {
                stack.isOf(Items.GOLDEN_APPLE) -> gapples += stack.count
                stack.isOf(Items.ENCHANTED_GOLDEN_APPLE) -> gapples += stack.count * 4
                stack.isOf(Items.POTION) || stack.isOf(Items.SPLASH_POTION) || stack.isOf(Items.LINGERING_POTION) ->
                    stack.get(DataComponentTypes.POTION_CONTENTS)?.effects?.forEach {
                        if (it.effectType.value().category == StatusEffectCategory.BENEFICIAL) effects.add(it.effectType)
                    }
            }
            if (depth > 0) return
            stack.get(DataComponentTypes.CONTAINER)?.iterateNonEmpty()?.forEach { take(it, depth + 1) }
            stack.get(DataComponentTypes.BUNDLE_CONTENTS)?.iterate()?.forEach { take(it, depth + 1) }
        }
        val inv = player.inventory
        for (i in 0 until inv.size()) take(inv.getStack(i), 0)
        // Schon getrunkene Tränke zählen mit (Leuchtfeuer-Wirkungen sind „ambient“ und zählen nicht).
        for (e in player.statusEffects) {
            if (!e.isAmbient && e.effectType.value().category == StatusEffectCategory.BENEFICIAL) effects.add(e.effectType)
        }
        return Kit(gapples, effects.size)
    }

    /** Schadensfaktor für Arius' Treffer bei diesem Vorrat. */
    fun factor(kit: Kit): Float {
        if (kit.gapples >= GAPPLES && kit.potions >= POTIONS) return HEAVY
        val g = (kit.gapples / GAPPLES.toFloat()).coerceIn(0f, 1f)
        val p = (kit.potions / POTIONS.toFloat()).coerceIn(0f, 1f)
        val prep = 0.55f * g + 0.45f * p
        return LIGHT + (MIDDLE_MAX - LIGHT) * prep
    }

    /**
     * Höchstschaden (nach Rüstung) aller Arius-Treffer an einem Spieler in [WINDOW] Ticks. Seit 1.16.1 bewusst hoch
     * (Crix: „er darf mich schon noch töten und mein Totem poppen, es ist ja ein Boss“): Er kann jeden töten, nur nicht
     * in einem Augenblick aus vollem Leben. Etwa 16 (leicht), 19 (mittel) und 26 (voll ausgerüstet) Lebenspunkte.
     */
    fun burstCap(factor: Float): Float = 22f * factor

    const val WINDOW = 60L
}
