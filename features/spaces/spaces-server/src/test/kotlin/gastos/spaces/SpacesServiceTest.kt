package gastos.spaces

import gastos.contracts.SpaceKind
import gastos.server.Database
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpacesServiceTest {
    private val service = SpacesService(
        Database.open(Files.createTempDirectory("gastos").resolve("test.db"), mapOf("spaces" to SpacesFeature.migrations)),
    )

    @Test
    fun personalIsPrivateAndHomeIsShared() = runBlocking {
        val ana = service.spacesOf("ana").associate { it.kind to it.id }
        val bia = service.spacesOf("bia").associate { it.kind to it.id }

        assertEquals(ana[SpaceKind.SHARED], bia[SpaceKind.SHARED])
        assertTrue(ana[SpaceKind.PERSONAL] != bia[SpaceKind.PERSONAL])
        assertTrue(service.canAccess("ana", ana.getValue(SpaceKind.PERSONAL)))
        assertFalse(service.canAccess("bia", ana.getValue(SpaceKind.PERSONAL)))
        assertFalse(service.canAccess("stranger", ana.getValue(SpaceKind.SHARED)))
    }

    @Test
    fun askingAgainCreatesNothing() = runBlocking {
        val first = service.spacesOf("ana")
        assertEquals(2, first.size)
        assertEquals(first, service.spacesOf("ana"))
    }
}
