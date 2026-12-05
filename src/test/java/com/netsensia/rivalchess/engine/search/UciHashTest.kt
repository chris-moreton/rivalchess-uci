package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.config.*
import com.netsensia.rivalchess.uci.UCIController
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalUnsignedTypes::class)
class UciHashTest {
    @Test fun hashAdvertisesActualDefaultAndSurvivesPosition() {
        val s = Search()
        val out = ByteArrayOutputStream()
        val uci = UCIController(s, 1, PrintStream(out))
        uci.processUCICommand("uci")
        assertTrue(out.toString().contains("Hash type spin default $DEFAULT_HASHTABLE_SIZE_MB "))
        uci.processUCICommand("setoption name Hash value 1")
        val hash = s.engineBoard.boardHashObject
        val index = hash.table.capacity
        assertEquals(65536, index)
        uci.processUCICommand("position startpos")
        assertEquals(index, hash.table.capacity)
    }
}
