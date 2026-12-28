package gastos.backup

import gastos.contracts.CopiesView
import gastos.contracts.CopyInfo
import gastos.contracts.CopyReason
import gastos.server.ApiFailure
import gastos.server.Database
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

/** Makes the copies of the running database, one at a time. */
class CopyService(private val database: Database, private val store: CopyStore) {
    private val mutex = Mutex()

    /** Never ends. A copy that failed or was missed is made as soon as it is possible. */
    suspend fun keepCopying() {
        while (true) {
            check()
            delay(10.minutes)
        }
    }

    suspend fun check() = exclusively { if (store.isDailyDue()) add(CopyReason.DAILY) else store.syncExtra() }

    suspend fun view(): CopiesView = exclusively { store.view() }

    suspend fun copyNow(): CopiesView = exclusively {
        add(CopyReason.MANUAL)
        store.view()
    }

    /** Lasts longer than the option to undo, which ends when the page is closed. */
    suspend fun beforeRestore() = exclusively { add(CopyReason.BEFORE_RESTORE) }

    suspend fun find(name: String): Pair<CopyInfo, Path> =
        exclusively { store.find(name) } ?: throw ApiFailure(404, "Esta cópia não existe mais")

    private suspend fun <T> exclusively(block: () -> T): T = mutex.withLock { withContext(Dispatchers.IO) { block() } }

    private fun add(reason: CopyReason) {
        store.add(reason) { target -> runBlocking { database.copyTo(target) } }
    }
}
