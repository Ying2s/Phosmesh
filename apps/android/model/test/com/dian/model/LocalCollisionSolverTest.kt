package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LocalCollisionSolverTest {
    private val circle = NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0)

    @Test
    fun dominoChainPushesUnpinnedNeighborsAndPreservesUntouchedHistoricalOverlaps() {
        val nodes =
            listOf(
                CollisionBox("a", LayoutPoint(0.0, 0.0), circle, pinned = false),
                CollisionBox("b", LayoutPoint(260.0, 0.0), circle, pinned = false),
                CollisionBox("c", LayoutPoint(430.0, 0.0), circle, pinned = false),
                CollisionBox("legacy-1", LayoutPoint(5000.0, 5000.0), circle, pinned = false),
                CollisionBox("legacy-2", LayoutPoint(5020.0, 5000.0), circle, pinned = false),
                CollisionBox("offscreen", LayoutPoint(3000.0, 0.0), circle, pinned = false),
            )
        val outcome =
            LocalCollisionSolver.solveDrag(nodes, "a", LayoutPoint(150.0, 0.0), gap = 16.0)
        val settled = assertIs<CollisionOutcome.Settled>(outcome)
        val updated = nodes.associate { it.id to it.origin }.toMutableMap()
        settled.moved.forEach { updated[it.id] = it.point }

        val shapeA = ShapeGeometry(updated.getValue("a"), circle)
        val shapeB = ShapeGeometry(updated.getValue("b"), circle)
        val shapeC = ShapeGeometry(updated.getValue("c"), circle)
        assertFalse(shapeA.overlaps(shapeB, 16.0))
        assertFalse(shapeB.overlaps(shapeC, 16.0))
        assertEquals(LayoutPoint(5000.0, 5000.0), updated.getValue("legacy-1"))
        assertEquals(LayoutPoint(5020.0, 5000.0), updated.getValue("legacy-2"))

        // Dragging directly onto an offscreen visible node pushes it cleanly too.
        val offscreenOutcome =
            LocalCollisionSolver.solveDrag(nodes, "a", LayoutPoint(3010.0, 0.0), gap = 16.0)
        val offscreenSettled = assertIs<CollisionOutcome.Settled>(offscreenOutcome)
        assertTrue(offscreenSettled.moved.any { it.id == "offscreen" })
    }

    @Test
    fun resizeKeepsCenterFixedPushesUnpinnedAndRejectsPinnedOverlap() {
        val wide = NodeGeometry(NodeShape.CAPSULE, 280.0, 120.0)
        val pinnedRootUnpinnedNeighbor =
            listOf(
                CollisionBox("root", LayoutPoint(0.0, 0.0), circle, pinned = true),
                CollisionBox("neighbor", LayoutPoint(170.0, 0.0), circle, pinned = false),
            )
        val pushed =
            assertIs<CollisionOutcome.Settled>(
                LocalCollisionSolver.solveResize(
                    pinnedRootUnpinnedNeighbor,
                    "root",
                    wide,
                    gap = 16.0,
                )
            )
        assertTrue(pushed.moved.none { it.id == "root" })
        val neighborMoved = pushed.moved.single { it.id == "neighbor" }
        val resizedRoot = ShapeGeometry(LayoutPoint(-60.0, 20.0), wide)
        assertFalse(resizedRoot.overlaps(ShapeGeometry(neighborMoved.point, circle), 16.0))

        val pinnedNeighbor =
            listOf(
                CollisionBox("root", LayoutPoint(0.0, 0.0), circle, pinned = false),
                CollisionBox("wall", LayoutPoint(170.0, 0.0), circle, pinned = true),
            )
        assertIs<CollisionOutcome.Rejected>(
            LocalCollisionSolver.solveResize(pinnedNeighbor, "root", wide, gap = 16.0)
        )
    }

    @Test
    fun insertAvoidsPinnedNodeAndRejectsImpossibleCageOrExceededBounds() {
        val pinned = listOf(CollisionBox("p", LayoutPoint(0.0, 0.0), circle, pinned = true))
        val near =
            assertIs<InsertOutcome.Settled>(
                LocalCollisionSolver.solveInsert(
                    pinned,
                    LayoutPoint(100.0, 0.0),
                    circle,
                    gap = 16.0,
                )
            )
        assertFalse(
            ShapeGeometry(near.origin, circle)
                .overlaps(ShapeGeometry(LayoutPoint(0.0, 0.0), circle), 16.0)
        )

        val rect = NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 200.0, 200.0)
        val cage =
            listOf(
                CollisionBox("n", LayoutPoint(0.0, -140.0), rect, true),
                CollisionBox("s", LayoutPoint(0.0, 140.0), rect, true),
                CollisionBox("w", LayoutPoint(-140.0, 0.0), rect, true),
                CollisionBox("e", LayoutPoint(140.0, 0.0), rect, true),
                CollisionBox("nw", LayoutPoint(-120.0, -120.0), rect, true),
                CollisionBox("ne", LayoutPoint(120.0, -120.0), rect, true),
                CollisionBox("sw", LayoutPoint(-120.0, 120.0), rect, true),
                CollisionBox("se", LayoutPoint(120.0, 120.0), rect, true),
            )
        assertIs<CollisionOutcome.Rejected>(
            LocalCollisionSolver.solveAnchoredInsert(
                cage,
                LayoutPoint(20.0, 20.0),
                circle,
                gap = 16.0,
            )
        )
        assertIs<InsertOutcome.Rejected>(
            LocalCollisionSolver.solveInsert(cage, LayoutPoint(20.0, 20.0), circle, gap = 16.0)
        )

        val tooMany =
            (0..LocalCollisionSolver.MAX_NODES).map {
                CollisionBox("n$it", LayoutPoint(it * 300.0, 0.0), circle, false)
            }
        assertIs<CollisionOutcome.Rejected>(
            LocalCollisionSolver.solveDrag(tooMany, "n0", LayoutPoint(10.0, 0.0))
        )
        assertIs<CollisionOutcome.Rejected>(
            LocalCollisionSolver.solveDrag(
                pinned.map { it.copy(pinned = false) },
                "p",
                LayoutPoint(LocalCollisionSolver.MAX_COORDINATE + 10.0, 0.0),
            )
        )
    }

    @Test
    fun autoArrangeSkipsPinnedNodesSeparatesVariedShapesAndHonorsCancellation() {
        val pinPos = LayoutPoint(-400.0, -250.0)
        val nodes =
            listOf(
                CollisionBox("pin", pinPos, circle, pinned = true),
                CollisionBox("a", LayoutPoint(0.0, 0.0), circle, pinned = false),
                CollisionBox(
                    "b",
                    LayoutPoint(10.0, 5.0),
                    NodeGeometry(NodeShape.CAPSULE, 240.0, 96.0),
                    pinned = false,
                ),
                CollisionBox(
                    "c",
                    LayoutPoint(-15.0, 10.0),
                    NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 180.0, 140.0),
                    pinned = false,
                ),
            )
        val edges = listOf(LayoutEdge("pin", "a"), LayoutEdge("a", "b"), LayoutEdge("b", "c"))
        assertIs<CollisionOutcome.Rejected>(AutoArrange.arrange(nodes, edges) { false })

        val outcome = AutoArrange.arrange(nodes, edges)
        check(outcome is CollisionOutcome.Settled) {
            "Expected Settled for varied shapes, got: $outcome"
        }
        val settled = outcome
        assertTrue(settled.moved.none { it.id == "pin" })
        val finalPos = nodes.associate { it.id to it.origin }.toMutableMap()
        settled.moved.forEach { finalPos[it.id] = it.point }
        val boxes = nodes.map { ShapeGeometry(finalPos.getValue(it.id), it.geometry) }
        for (i in boxes.indices) {
            for (j in i + 1 until boxes.size) {
                assertFalse(boxes[i].overlaps(boxes[j], 16.0))
            }
        }
    }

    @Test
    fun autoArrangeSettlesDense200NodeStarWithZeroOverlap() {
        val legacyBox = NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 140.0, 76.0)
        for (geometry in listOf(circle, legacyBox)) {
            val nodes =
                (0 until 200).map { index ->
                    val col = index % 10
                    val row = index / 10
                    CollisionBox(
                        "s$index",
                        LayoutPoint((col - 5) * 170.0, (row - 10) * 115.0),
                        geometry,
                        pinned = false,
                    )
                }
            val edges = (1 until 200).map { LayoutEdge("s0", "s$it") }
            val outcome = AutoArrange.arrange(nodes, edges)
            check(outcome is CollisionOutcome.Settled) {
                "Expected Settled for 200-node star ($geometry), got: $outcome"
            }
            val finalPos = nodes.associate { it.id to it.origin }.toMutableMap()
            outcome.moved.forEach { finalPos[it.id] = it.point }
            val boxes = nodes.map { ShapeGeometry(finalPos.getValue(it.id), it.geometry) }
            for (i in boxes.indices) {
                for (j in i + 1 until boxes.size) {
                    assertFalse(boxes[i].overlaps(boxes[j], AutoArrange.DEFAULT_ARRANGE_GAP))
                }
            }
        }
    }
}
