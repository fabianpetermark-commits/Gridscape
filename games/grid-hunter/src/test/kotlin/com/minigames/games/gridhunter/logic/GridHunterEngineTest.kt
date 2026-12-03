package com.minigames.games.gridhunter.logic

import com.minigames.core.models.Difficulty
import com.minigames.core.models.Direction
import com.minigames.core.models.GamePhase
import com.minigames.core.models.GridBounds
import com.minigames.core.models.GridPoint
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class GridHunterEngineTest {

    private val engine = GridHunterEngine()

    @Test
    fun `progressive difficulty follows the agreed level bands`() {
        assertEquals(Difficulty.EASY, GridHunterConfig.forProgressiveLevel(1).difficulty)
        assertEquals(Difficulty.EASY, GridHunterConfig.forProgressiveLevel(10).difficulty)
        assertEquals(Difficulty.MEDIUM, GridHunterConfig.forProgressiveLevel(11).difficulty)
        assertEquals(Difficulty.MEDIUM, GridHunterConfig.forProgressiveLevel(15).difficulty)
        assertEquals(Difficulty.HARD, GridHunterConfig.forProgressiveLevel(16).difficulty)
        assertEquals(Difficulty.HARD, GridHunterConfig.forProgressiveLevel(35).difficulty)
        assertEquals(Difficulty.INSANE, GridHunterConfig.forProgressiveLevel(36).difficulty)
    }

    @Test
    fun `progressive insane speed increases every ten levels without a gameplay cap`() {
        val base = GridHunterConfig.forProgressiveLevel(36)
        val firstIncrease = GridHunterConfig.forProgressiveLevel(46)
        val secondIncrease = GridHunterConfig.forProgressiveLevel(56)
        val farFuture = GridHunterConfig.forProgressiveLevel(500)
        assertEquals(0, base.progressiveSpeedStep)
        assertEquals(1, firstIncrease.progressiveSpeedStep)
        assertEquals(2, secondIncrease.progressiveSpeedStep)
        assertTrue(firstIncrease.pursuerIntervalMs < base.pursuerIntervalMs)
        assertTrue(firstIncrease.interceptorIntervalMs < base.interceptorIntervalMs)
        assertTrue(secondIncrease.pursuerIntervalMs < firstIncrease.pursuerIntervalMs)
        assertTrue(secondIncrease.interceptorIntervalMs < firstIncrease.interceptorIntervalMs)
        assertTrue(farFuture.pursuerIntervalMs < secondIncrease.pursuerIntervalMs)
        assertTrue(farFuture.interceptorIntervalMs < secondIncrease.interceptorIntervalMs)
        assertTrue(farFuture.pursuerIntervalMs > 0L)
        assertTrue(farFuture.interceptorIntervalMs > 0L)
    }

    @ParameterizedTest
    @EnumSource(Difficulty::class)
    fun `generated levels satisfy fairness and reachability invariants across seeds`(
        difficulty: Difficulty,
    ) {
        val config = GridHunterConfig.forDifficulty(difficulty)

        for (seed in 1L..50L) {
            val state = engine.createInitialState(config, seed = seed)

            assertEquals(GamePhase.READY, state.phase)
            assertEquals(8, state.bounds.width)
            assertEquals(8, state.bounds.height)

            assertTrue(state.bounds.contains(state.player.position))
            assertTrue(state.bounds.contains(state.exitPosition))
            assertNotEquals(state.player.position, state.exitPosition)
            assertTrue(state.player.position.manhattanDistanceTo(state.exitPosition) >= 5)

            for (enemy in state.enemies) {
                assertTrue(state.bounds.contains(enemy.position))
                assertNotEquals(state.player.position, enemy.position)
                assertNotEquals(state.exitPosition, enemy.position)
                assertTrue(state.player.position.manhattanDistanceTo(enemy.position) >= 5)
            }

            if (difficulty == Difficulty.INSANE) {
                assertTrue(state.obstacles.size in 5..10)
            } else {
                assertTrue(state.obstacles.isEmpty())
            }
            assertFalse(state.player.position in state.obstacles)
            assertFalse(state.exitPosition in state.obstacles)
            assertTrue(state.enemies.none { it.position in state.obstacles })

            val openNeighbors = state.bounds.validNeighbors(state.player.position)
                .count { it !in state.obstacles }
            assertTrue(openNeighbors >= 2)

            val pathToExit = GridPathfinder.findShortestPath(
                bounds = state.bounds,
                start = state.player.position,
                goal = state.exitPosition,
                blockedCells = state.obstacles,
            )
            assertTrue(pathToExit.isNotEmpty())
        }
    }


    @Test
    fun `difficulty levels use the intended enemy roles and counts`() {
        assertEquals(
            listOf(EnemyRole.PURSUER),
            engine.createInitialState(GridHunterConfig.forDifficulty(Difficulty.EASY), seed = 1L)
                .enemies.map { it.role },
        )
        assertEquals(
            listOf(EnemyRole.INTERCEPTOR),
            engine.createInitialState(GridHunterConfig.forDifficulty(Difficulty.MEDIUM), seed = 1L)
                .enemies.map { it.role },
        )
        assertEquals(
            listOf(EnemyRole.PURSUER, EnemyRole.INTERCEPTOR),
            engine.createInitialState(GridHunterConfig.forDifficulty(Difficulty.HARD), seed = 1L)
                .enemies.map { it.role },
        )
        assertEquals(
            listOf(EnemyRole.PURSUER, EnemyRole.INTERCEPTOR),
            engine.createInitialState(GridHunterConfig.forDifficulty(Difficulty.INSANE), seed = 1L)
                .enemies.map { it.role },
        )
    }

    @Test
    fun `interceptor target stays stable until the player moves`() {
        val initial = engine.createInitialState(
            GridHunterConfig.forDifficulty(Difficulty.MEDIUM),
            seed = 42L,
        )
        val enemy = initial.enemies.single()
        val standingStill = initial.copy(
            phase = GamePhase.PLAYING,
            elapsedPlayTimeMs = 0L,
            moveCount = 0,
        )
        val laterWhileStill = standingStill.copy(elapsedPlayTimeMs = 5_000L)

        assertEquals(
            GridHunterAi.chooseNextPosition(standingStill, enemy),
            GridHunterAi.chooseNextPosition(laterWhileStill, enemy),
        )
    }

    @Test
    fun `player movement respects grid boundaries and obstacles`() {
        val baseState = GridHunterState(
            config = GridHunterConfig.forDifficulty(Difficulty.EASY),
            phase = GamePhase.PLAYING,
            player = PlayerEntity(position = GridPoint(0, 0)),
            enemies = emptyList(),
            exitPosition = GridPoint(7, 7),
            obstacles = setOf(GridPoint(1, 0)),
        )

        val afterOutOfBounds = engine.onCommand(baseState, GridHunterCommand.Move(Direction.LEFT))
        assertEquals(GridPoint(0, 0), afterOutOfBounds.player.position)
        assertEquals(0, afterOutOfBounds.moveCount)

        val afterObstacle = engine.onCommand(baseState, GridHunterCommand.Move(Direction.RIGHT))
        assertEquals(GridPoint(0, 0), afterObstacle.player.position)
        assertEquals(0, afterObstacle.moveCount)

        val afterValidMove = engine.onCommand(baseState, GridHunterCommand.Move(Direction.DOWN))
        assertEquals(GridPoint(0, 1), afterValidMove.player.position)
        assertEquals(1, afterValidMove.moveCount)
    }

    @Test
    fun `reaching unoccupied exit starts next round with exitsReached incremented`() {
        val state = GridHunterState(
            config = GridHunterConfig.forDifficulty(Difficulty.EASY),
            phase = GamePhase.PLAYING,
            player = PlayerEntity(position = GridPoint(6, 7)),
            enemies = emptyList(),
            exitPosition = GridPoint(7, 7),
            moveCount = 5,
            exitsReached = 0,
        )

        val result = engine.onCommand(state, GridHunterCommand.Move(Direction.RIGHT))

        // Continuous play: phase stays PLAYING, exitsReached incremented
        assertEquals(GamePhase.PLAYING, result.phase)
        assertEquals(1, result.exitsReached)
        // Move count carried over (the move itself added 1, so >= 6)
        assertTrue(result.moveCount >= 6)
        // New level generated: bounds still correct
        assertEquals(8, result.bounds.width)
        assertEquals(8, result.bounds.height)
        // Player is on a valid cell
        assertTrue(result.bounds.contains(result.player.position))
        // Exit is on a valid cell and not on the player
        assertTrue(result.bounds.contains(result.exitPosition))
        assertNotEquals(result.player.position, result.exitPosition)
    }

    @Test
    fun `enemy stepping onto player transitions to GAME_OVER`() {
        val config = GridHunterConfig.forDifficulty(Difficulty.EASY)
        val initial = engine.createInitialState(config, seed = 42L)
        val scenario = initial.copy(
            phase = GamePhase.PLAYING,
            player = PlayerEntity(position = GridPoint(2, 2)),
            enemies = listOf(
                initial.enemies.first().copy(
                    role = EnemyRole.PURSUER,
                    position = GridPoint(2, 1),
                    previousPosition = GridPoint(2, 1),
                ),
            ),
            exitPosition = GridPoint(7, 7),
            obstacles = emptySet(),
        )

        val afterTick = engine.onTick(scenario, deltaMillis = config.pursuerIntervalMs)
        assertEquals(GridPoint(2, 2), afterTick.enemies.first().position)
        assertEquals(GamePhase.GAME_OVER, afterTick.phase)
    }


    @Test
    fun `player moving directly onto an enemy causes game over immediately`() {
        val config = GridHunterConfig.forDifficulty(Difficulty.EASY).copy(playerMoveCooldownMs = 0L)
        val state = GridHunterState(
            config = config,
            phase = GamePhase.PLAYING,
            player = PlayerEntity(position = GridPoint(2, 2)),
            enemies = listOf(
                EnemyEntity(
                    id = 1,
                    role = EnemyRole.PURSUER,
                    position = GridPoint(3, 2),
                    scheduler = com.minigames.core.engine.IntervalScheduler(config.pursuerIntervalMs),
                ),
            ),
            exitPosition = GridPoint(7, 7),
        )

        val result = engine.onCommand(state, GridHunterCommand.Move(Direction.RIGHT))

        assertEquals(GridPoint(3, 2), result.player.position)
        assertEquals(GamePhase.GAME_OVER, result.phase)
        assertEquals(0, result.exitsReached)
    }

    @Test
    fun `moving onto an occupied exit is a collision not a completed round`() {
        val config = GridHunterConfig.forDifficulty(Difficulty.EASY).copy(playerMoveCooldownMs = 0L)
        val exit = GridPoint(3, 2)
        val state = GridHunterState(
            config = config,
            phase = GamePhase.PLAYING,
            player = PlayerEntity(position = GridPoint(2, 2)),
            enemies = listOf(
                EnemyEntity(
                    id = 1,
                    role = EnemyRole.PURSUER,
                    position = exit,
                    scheduler = com.minigames.core.engine.IntervalScheduler(config.pursuerIntervalMs),
                ),
            ),
            exitPosition = exit,
            exitsReached = 4,
        )

        val result = engine.onCommand(state, GridHunterCommand.Move(Direction.RIGHT))

        assertEquals(GamePhase.GAME_OVER, result.phase)
        assertEquals(4, result.exitsReached)
        assertEquals(exit, result.player.position)
    }

    @Test
    fun `non playing states ignore commands and ticks`() {
        val config = GridHunterConfig.forDifficulty(Difficulty.EASY)
        val ready = GridHunterState(
            config = config,
            phase = GamePhase.READY,
            player = PlayerEntity(position = GridPoint(2, 2)),
            enemies = emptyList(),
            exitPosition = GridPoint(7, 7),
        )

        val afterCommand = engine.onCommand(ready, GridHunterCommand.Move(Direction.RIGHT))
        val afterTick = engine.onTick(ready, deltaMillis = 1_000L)

        assertEquals(ready, afterCommand)
        assertEquals(ready, afterTick)
    }

    @Test
    fun `pathfinder routes around walls cleanly`() {
        val bounds = GridBounds(4, 4)
        val obstacles = setOf(
            GridPoint(1, 0),
            GridPoint(1, 1),
            GridPoint(1, 2),
        )

        val path = GridPathfinder.findShortestPath(
            bounds = bounds,
            start = GridPoint(0, 0),
            goal = GridPoint(2, 0),
            blockedCells = obstacles,
        )

        assertEquals(GridPoint(0, 0), path.first())
        assertEquals(GridPoint(2, 0), path.last())
        assertTrue(path.none { it in obstacles })
        assertEquals(9, path.size)
    }
}
