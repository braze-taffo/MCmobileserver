package com.mcmobile.server.core

import com.mcmobile.server.core.manage.Addons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreInstallerBatchPlanTest {

    private fun ver(id: String, project: String, number: String) = Addons.Version(
        id = id,
        project = project,
        name = "$project-$number",
        number = number,
        loaders = listOf("paper"),
        games = listOf("1.21.4"),
        files = emptyList(),
        dependencies = emptyList(),
    )

    @Test
    fun mergesSharedDependencyWithoutDuplication() {
        val dep1 = ver("dep-v1", "shared-lib", "1.0.0")
        val modA = ver("a-v1", "plugin-a", "1.0.0")
        val modB = ver("b-v1", "plugin-b", "2.0.0")

        val merged = CoreInstaller.mergeBatchAddonPlans(
            listOf(
                CoreInstaller.BatchAddonPlan("plugin-a", "Plugin A", "1.0.0", listOf(dep1, modA)),
                CoreInstaller.BatchAddonPlan("plugin-b", "Plugin B", "2.0.0", listOf(dep1, modB)),
            ),
        )
        assertEquals(2, merged.accepted.size)
        assertTrue(merged.conflicts.isEmpty())
        assertEquals(listOf("dep-v1", "a-v1", "b-v1"), merged.versionsToInstall.map { it.id })
    }

    @Test
    fun rejectsConflictingSecondAddonWithoutOverwritingPinnedDependency() {
        val depV1 = ver("dep-v1", "shared-lib", "1.0.0")
        val depV2 = ver("dep-v2", "shared-lib", "2.0.0")
        val modA = ver("a-v1", "plugin-a", "1.0.0")
        val modB = ver("b-v1", "plugin-b", "2.0.0")

        val merged = CoreInstaller.mergeBatchAddonPlans(
            listOf(
                CoreInstaller.BatchAddonPlan("plugin-a", "Plugin A", "1.0.0", listOf(depV1, modA)),
                CoreInstaller.BatchAddonPlan("plugin-b", "Plugin B", "2.0.0", listOf(depV2, modB)),
            ),
        )
        assertEquals(listOf("plugin-a"), merged.accepted.map { it.projectId })
        assertEquals(1, merged.conflicts.size)
        assertFalse(merged.conflicts.single().success)
        assertEquals("plugin-b", merged.conflicts.single().projectId)
        assertEquals(listOf("dep-v1", "a-v1"), merged.versionsToInstall.map { it.id })
    }

    @Test
    fun rejectsCrossProjectIncompatibleModsSuchAsStarlightAndPhosphor() {
        val starlight = ver("sl-1", "starlight", "1.1.1").copy(
            incompatibilities = listOf(null to "phosphor"),
        )
        val phosphor = ver("ph-1", "phosphor", "0.8.1")

        val merged = CoreInstaller.mergeBatchAddonPlans(
            listOf(
                CoreInstaller.BatchAddonPlan("starlight", "Starlight", "1.1.1", listOf(starlight)),
                CoreInstaller.BatchAddonPlan("phosphor", "Phosphor", "0.8.1", listOf(phosphor)),
            ),
        )
        assertEquals(listOf("starlight"), merged.accepted.map { it.projectId })
        assertEquals(1, merged.conflicts.size)
        assertEquals("phosphor", merged.conflicts.single().projectId)
        assertEquals(listOf("sl-1"), merged.versionsToInstall.map { it.id })
    }

    @Test
    fun rejectsIntraPlanIncompatibleDependencies() {
        val depB = ver("b-1", "lib-b", "1.0").copy(incompatibilities = listOf(null to "lib-c"))
        val depC = ver("c-1", "lib-c", "1.0")
        val modA = ver("a-1", "mod-a", "1.0")

        val merged = CoreInstaller.mergeBatchAddonPlans(
            listOf(
                CoreInstaller.BatchAddonPlan("mod-a", "Mod A", "1.0", listOf(depB, depC, modA)),
            ),
        )
        assertTrue(merged.accepted.isEmpty())
        assertEquals(1, merged.conflicts.size)
        assertTrue(merged.versionsToInstall.isEmpty())
    }
}
