package com.aiyu.relay.feature.share

import org.junit.Assert.assertEquals
import org.junit.Test

class TransfersTest {
    private fun t(id: String, outgoing: Boolean = false, state: TransferState = TransferState.Done) =
        Transfer(id, "pc", "PC", outgoing, "$id.bin", 10, state = state, uri = "content://x/$id")

    @Test
    fun afterRestartSendsFailAndReceivesWait() {
        val out = Transfers.afterRestart(
            listOf(t("a", outgoing = true, state = TransferState.Active), t("b", state = TransferState.Active), t("c")),
        )
        assertEquals(listOf(TransferState.Failed, TransferState.Waiting, TransferState.Done), out.map { it.state })
    }

    @Test
    fun capDropsOldestFinishedAndKeepsActive() {
        val active = t("old-active", state = TransferState.Active)
        val list = (0 until Transfers.MAX).map { t("n$it") } + active + t("oldest")
        val capped = Transfers.cap(list)
        assertEquals(Transfers.MAX, capped.size)
        assert(active in capped)
        assert(capped.none { it.id == "oldest" || it.id == "n${Transfers.MAX - 1}" })
    }
}
