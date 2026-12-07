package com.netsensia.rivalchess.engine.search

import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalUnsignedTypes::class)
class AspirationStopTest {
    @Test fun failLowAfterStopDoesNotStartAnotherRootSearch() {
        val s = Search()
        s.abortingSearch = true
        val method = Search::class.java.declaredMethods.single { it.name == "aspirationSearch" }
        method.isAccessible = true
        method.invoke(s, 2, 1, 2, 1)
        assertTrue("aborted fail-low retried", s.nodes <= 1)
    }
}
