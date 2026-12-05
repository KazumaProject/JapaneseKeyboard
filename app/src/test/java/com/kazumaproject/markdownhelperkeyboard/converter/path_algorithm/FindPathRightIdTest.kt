package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

import com.kazumaproject.graph.MozcNodeType
import com.kazumaproject.graph.Node
import org.junit.Assert.assertEquals
import org.junit.Test

class FindPathRightIdTest {
    private val costs = ShortArray(16) { 10 }

    @Test
    fun multiNodePathAssignsFirstNodeLeftIdAndLastNodeRightId() {
        val finder = FindPath()
        val firstNode = Node(
            l = 1,
            r = 2,
            score = 100,
            f = 0,
            tango = "今日",
            len = 3,
            yomiUsed = "きょう",
            sPos = 0,
        )
        val secondNode = Node(
            l = 2,
            r = 3,
            score = 120,
            f = 0,
            tango = "は良い",
            len = 3,
            yomiUsed = "はいい",
            sPos = 3,
        )
        val input = "きょうはいい"

        for (bunsetsu in listOf(false, true)) {
            val graph = mutableMapOf(
                0 to mutableListOf(
                    Node(0, 0, 0, 0, tango = "BOS", len = 0, yomiUsed = "BOS", sPos = 0, mozcNodeType = MozcNodeType.BOS)
                ),
                3 to mutableListOf(firstNode.copy()),
                6 to mutableListOf(secondNode.copy()),
                7 to mutableListOf(
                    Node(0, 0, 0, 0, tango = "EOS", len = 0, yomiUsed = "EOS", sPos = 7, mozcNodeType = MozcNodeType.EOS)
                ),
            )

            val candidate = if (bunsetsu) {
                finder.backwardAStarWithBunsetsu(
                    graph = graph,
                    length = input.length,
                    connectionIds = costs,
                    connectionMatrixSize = 4,
                    n = 1,
                    originalInput = input,
                ).candidates.single()
            } else {
                finder.backwardAStar(
                    graph = graph,
                    length = input.length,
                    connectionIds = costs,
                    connectionMatrixSize = 4,
                    n = 1,
                    originalInput = input,
                ).single()
            }

            assertEquals("今日は良い", candidate.string)
            assertEquals("bunsetsu=$bunsetsu leftId", 1.toShort(), candidate.leftId)
            assertEquals("bunsetsu=$bunsetsu rightId", 3.toShort(), candidate.rightId)
        }
    }
}
