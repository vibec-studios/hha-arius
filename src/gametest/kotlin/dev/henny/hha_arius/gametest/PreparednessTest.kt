package dev.henny.hha_arius.gametest

import dev.henny.hha_arius.boss.Preparedness
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.minecraft.component.DataComponentTypes
import net.minecraft.component.type.ContainerComponent
import net.minecraft.component.type.PotionContentsComponent
import net.minecraft.item.ItemStack
import net.minecraft.item.Items
import net.minecraft.potion.Potions

/** Seit 1.16.0: Arius' Schadensfaktor folgt dem Vorrat im Inventar (leicht < mittel < voll ausgerüstet). */
class PreparednessTest : FabricClientGameTest {

    override fun runTest(context: ClientGameTestContext) {
        if (System.getProperty("arius.verify") != null) return
        context.worldBuilder().create().use { sp ->
            context.waitTicks(20)
            sp.server.runOnServer<RuntimeException> { srv ->
                val p = srv.playerManager.playerList.first()
                val inv = p.inventory
                fun potion(item: net.minecraft.item.Item, potion: net.minecraft.registry.entry.RegistryEntry<net.minecraft.potion.Potion>) =
                    ItemStack(item).also { it.set(DataComponentTypes.POTION_CONTENTS, PotionContentsComponent(potion)) }

                inv.clear()
                inv.insertStack(ItemStack(Items.ENDER_PEARL, 16))
                inv.insertStack(ItemStack(Items.WIND_CHARGE, 32))
                inv.insertStack(ItemStack(Items.GOLDEN_CARROT, 64))
                inv.insertStack(ItemStack(Items.GOLDEN_APPLE, 12))
                val light = Preparedness.scan(p)
                check(light == Preparedness.Kit(12, 0)) { "light kit scanned as $light" }
                val fLight = Preparedness.factor(light)

                // Wie im Bericht: Stacks Goldäpfel, Stärke II und Tempo.
                inv.insertStack(ItemStack(Items.GOLDEN_APPLE, 52))
                inv.insertStack(potion(Items.POTION, Potions.STRONG_STRENGTH))
                inv.insertStack(potion(Items.SPLASH_POTION, Potions.SWIFTNESS))
                val middle = Preparedness.scan(p)
                check(middle == Preparedness.Kit(64, 2)) { "middle kit scanned as $middle" }
                val fMiddle = Preparedness.factor(middle)

                // Voll: dazu drei weitere Wirkungen, eine davon in einer Shulkerkiste.
                inv.insertStack(potion(Items.POTION, Potions.REGENERATION))
                inv.insertStack(potion(Items.LINGERING_POTION, Potions.FIRE_RESISTANCE))
                val box = ItemStack(Items.SHULKER_BOX)
                box.set(DataComponentTypes.CONTAINER, ContainerComponent.fromStacks(listOf(potion(Items.POTION, Potions.TURTLE_MASTER))))
                inv.insertStack(box)
                val heavy = Preparedness.scan(p)
                check(heavy.gapples == 64 && heavy.potions >= 5) { "heavy kit scanned as $heavy" }
                val fHeavy = Preparedness.factor(heavy)

                check(fLight < fMiddle && fMiddle < 1f && fHeavy > 1f) { "factors light=$fLight middle=$fMiddle heavy=$fHeavy" }
                println("[PreparednessTest] light=$fLight middle=$fMiddle heavy=$fHeavy")
                inv.clear()
            }
        }
    }
}
