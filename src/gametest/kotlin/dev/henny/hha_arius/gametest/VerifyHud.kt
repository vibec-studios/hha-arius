package dev.henny.hha_arius.gametest

import dev.henny.hha.api.client.HudCooldowns
import dev.henny.hha_arius.HhaArius
import dev.henny.hha_arius.gear.FrostBank
import dev.henny.hha_arius.gear.GearItems
import dev.henny.hha_arius.gear.art.ArtSelfS2C
import dev.henny.hha_arius.gear.art.GauntletMode
import dev.henny.hha_arius.gear.art.GauntletsItem
import dev.henny.hha_arius.gear.art.Spell
import dev.henny.hha_arius.gear.client.art.ArtClient
import dev.henny.hha_arius.gear.client.art.SpellWheelScreen
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking
import net.minecraft.client.gui.screen.ingame.InventoryScreen
import net.minecraft.client.network.ClientPlayerEntity
import net.minecraft.entity.EquipmentSlot
import net.minecraft.registry.Registries

/** Sichtprüfung für HUD-Abklingzeiten (bereit + abklingend), Zauberrad, Inventar und Items in der Hand. */
class VerifyHud : FabricClientGameTest {

    private val gearIcons = setOf("white_core", "frost_step", "art/white_hole", "art/clear_cut", "counter", "wingscale")
        .map { HhaArius.id("hud/$it") }.toSet()

    private fun gearState(player: ClientPlayerEntity, cooling: Boolean): Boolean {
        val entries = HudCooldowns.all().filter { it.icon in gearIcons }
        return entries.map { it.icon }.toSet() == gearIcons && entries.all { entry ->
            val stack = entry.provider(player)
            stack != null && !stack.isEmpty && player.itemCooldownManager.isCoolingDown(stack) == cooling
        }
    }

    override fun runTest(context: ClientGameTestContext) = VerifyKit.run(context, "hud") {
        client { it.options.guiScale.value = 2 }
        cmd("gamemode survival @p")
        cmd("weather clear")
        cmd("execute at @p run fill ~-24 240 ~-24 ~24 240 ~24 minecraft:snow_block")
        cmd("execute at @p run tp @p ~ 241 ~ 0 58")
        cmd("item replace entity @p weapon.offhand with hha_arius:nivaris_wingscale")
        settle()

        // 1. HHA-Cooldown-Leiste: alle sechs Ausrüstungsfähigkeiten bereit und abklingend auf Schnee.
        check(waitUntil(80, 2) {
            client { c -> c.player?.let { gearState(it, false) } == true }
        }) { "Nicht alle sechs Ausrüstungs-Symbole bereit im Client" }
        shot("gear_ready")
        if (java.lang.Boolean.getBoolean("arius.verify.anim")) burst("gear_anim", 6, 3)

        server { srv ->
            val p = player(srv)
            for (stack in listOf(
                p.getEquippedStack(EquipmentSlot.CHEST), p.getEquippedStack(EquipmentSlot.LEGS),
                p.mainHandStack, p.offHandStack,
            )) p.itemCooldownManager.set(stack, 140)
            p.itemCooldownManager.set(GearItems.CLEAR_CUT_GROUP, 140)
            p.itemCooldownManager.set(GearItems.WHITE_HOLE_GROUP, 140)
        }
        tick(50)
        check(client { c -> gearState(checkNotNull(c.player), true) }) { "Ausrüstungs-Abklingzeiten fehlen im Client" }
        shot("gear_cooldown")

        // 2. Handschuhe: Nahkampf-Modus + Magiemodus (alle 18 Zauber bereit und mitten im Cooldown-Sweep).
        cmd("item replace entity @p hotbar.0 with hha_arius:arius_gauntlets[hha_arius:gauntlet_mode=0]")
        check(waitUntil(60, 2) {
            client { c ->
                val stack = checkNotNull(c.player).mainHandStack
                GauntletsItem.isGauntlets(stack) && GauntletsItem.mode(stack) == GauntletMode.MELEE
            }
        }) { "Nahkampf-Handschuhe fehlen im Client" }
        tick(4)
        shot("gauntlets_melee")

        cmd("item replace entity @p hotbar.0 with hha_arius:arius_gauntlets[hha_arius:gauntlet_mode=1]")
        check(waitUntil(80, 2) {
            client { c ->
                val stack = checkNotNull(c.player).mainHandStack
                GauntletsItem.isGauntlets(stack) && GauntletsItem.mode(stack) == GauntletMode.MAGIC
            }
        }) { "Magie-Handschuhe fehlen im Client" }
        tick(10)

        for (spell in Spell.entries) {
            // Bereit
            server { srv ->
                ServerPlayNetworking.send(
                    player(srv),
                    ArtSelfS2C(spell.ordinal, spell.ordinal, IntArray(Spell.entries.size), 0, 0, false, IntArray(Spell.entries.size)),
                )
            }
            check(waitUntil(60, 2) {
                client { ArtClient.selected == spell && ArtClient.cooldownLeft(spell) == 0L }
            }) { "Bereiter HUD-Zustand fehlt für ${spell.key}" }
            shot("spell_${spell.key}_ready")

            // Mitten in der Abklingzeit (100 Ticks Start, 35 Ticks später = 65 % Sweep sichtbar)
            server { srv ->
                val cooldowns = IntArray(Spell.entries.size)
                cooldowns[spell.ordinal] = 100
                ServerPlayNetworking.send(
                    player(srv),
                    ArtSelfS2C(spell.ordinal, spell.ordinal, cooldowns, 0, 0, false, IntArray(Spell.entries.size)),
                )
            }
            check(waitUntil(60, 2) {
                client { ArtClient.selected == spell && ArtClient.cooldownLeft(spell) > 0L }
            }) { "Abklingzeit fehlt für ${spell.key}" }
            tick(35)
            shot("spell_${spell.key}_cd")
        }

        // 3. Zauberrad (Schulen + Trank-Leiste)
        client { c -> ArtClient.techKey()?.let { c.setScreen(SpellWheelScreen(it)) } }
        tick(2)
        shot("wheel_schools")
        client { it.setScreen(null) }

        // 4. Alle sieben überarbeiteten 2D-Items im Inventar + Frostspeicher-Füllstände + in der Hand
        verifyItems()
        log("HUD und Items vollständig geprüft: ${gearIcons.size} Ausrüstungs-Icons, ${Spell.entries.size} Zauber, 7 Items.")
    }

    private fun VerifyKit.verifyItems() {
        val names = listOf(
            "echo_of_eirholm",
            "eirholm_seal",
            "eirholm_upgrade_smithing_template",
            "white_blade_armor_trim_smithing_template",
            "frost_bank",
            "heartfrost",
            "nivaris_scale",
        )
        for ((slot, id) in names.withIndex()) cmd("item replace entity @p hotbar.$slot with hha_arius:$id")
        val cap = server { FrostBank.capacity() }
        cmd("item replace entity @p hotbar.7 with hha_arius:frost_bank[hha_arius:bank_amount=${cap / 2}]")
        cmd("item replace entity @p hotbar.8 with hha_arius:frost_bank[hha_arius:bank_amount=$cap]")
        // Unberührte Referenz-Items in obere Inventarreihe zum direkten Vergleich
        cmd("item replace entity @p inventory.0 with hha_arius:nivaris_wingscale")
        cmd("item replace entity @p weapon.offhand with minecraft:air")

        check(waitUntil(80, 2) {
            client { c ->
                val inv = checkNotNull(c.player).inventory
                val banks = listOf(4, 7, 8).map { inv.getStack(it) }
                names.indices.all { Registries.ITEM.getId(inv.getStack(it).item) == HhaArius.id(names[it]) } &&
                    banks.all { it.isOf(GearItems.FROST_BANK) && it.isItemBarVisible } &&
                    banks.map { it.itemBarStep } == listOf(0, 6, 13)
            }
        }) { "Inventar oder Frostspeicher-Balken fehlen im Client" }

        client { c -> c.setScreen(InventoryScreen(checkNotNull(c.player))) }
        tick(2)
        shot("items_inventory")
        client { it.setScreen(null) }

        // In der Hand (Hotbar + First-Person-Ansicht)
        for ((slot, id) in names.withIndex()) {
            client { checkNotNull(it.player).inventory.selectedSlot = slot }
            tick(12)
            shot("held_$id")
        }
    }
}
