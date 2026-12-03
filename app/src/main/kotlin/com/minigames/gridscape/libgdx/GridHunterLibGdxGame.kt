package com.minigames.gridscape.libgdx

import android.util.Log
import com.badlogic.gdx.Game
import com.badlogic.gdx.Gdx
import com.badlogic.gdx.InputAdapter
import com.badlogic.gdx.ScreenAdapter
import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.GL20
import com.badlogic.gdx.graphics.OrthographicCamera
import com.badlogic.gdx.graphics.g2d.BitmapFont
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import com.badlogic.gdx.graphics.glutils.ShapeRenderer
import com.minigames.core.engine.GameSession
import com.minigames.gridscape.diagnostics.DiagnosticLog
import com.minigames.core.models.Difficulty
import com.minigames.core.models.Direction
import com.minigames.core.models.GamePhase
import com.minigames.core.models.GridPoint
import com.minigames.core.storage.RadialControllerSide
import com.minigames.core.storage.RadialControllerSize
import com.minigames.games.gridhunter.logic.EnemyRole
import com.minigames.games.gridhunter.logic.GridHunterCommand
import com.minigames.games.gridhunter.logic.GridHunterConfig
import com.minigames.games.gridhunter.logic.GridHunterEngine
import com.minigames.games.gridhunter.logic.GridHunterState
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val TAG = "GridHunterLibGdx"

class GridHunterLibGdxGame(
    private val difficulty: Difficulty,
    private val radialSide: RadialControllerSide,
    private val radialSize: RadialControllerSize,
    private val radialOpacity: Float,
    private val onExit: () -> Unit,
) : Game() {

    override fun create() {
        DiagnosticLog.info("libGDX Game.create entered; difficulty=$difficulty")
        setScreen(GridHunterPrototypeScreen(difficulty, radialSide, radialSize, radialOpacity, onExit))
        DiagnosticLog.info("libGDX Game.create completed; screen installed")
    }

    override fun dispose() {
        Log.d(TAG, "Game.dispose()")
        super.dispose()
    }
}

private class GridHunterPrototypeScreen(
    private val difficulty: Difficulty,
    private val radialSide: RadialControllerSide,
    private val radialSize: RadialControllerSize,
    radialOpacity: Float,
    private val onExit: () -> Unit,
) : ScreenAdapter() {

    // -------------------------------------------------------------------------
    // Game state — read on the render thread, written by coroutines via
    // Gdx.app.postRunnable so all mutations happen on the GL thread.
    // -------------------------------------------------------------------------
    private val session = GameSession(
        engine = GridHunterEngine(),
        initialConfig = GridHunterConfig.forDifficulty(difficulty).copy(bounds = com.minigames.core.models.GridBounds(48, 48)),
    )
    private var state: GridHunterState? = session.state.value

    // Coroutine scope is created in show() and cancelled in hide()/dispose().
    // Using Dispatchers.Default keeps coroutines off the GL thread; state
    // mutations are posted back via Gdx.app.postRunnable.
    private var scope: CoroutineScope? = null
    private var screenVisible = false
    private var screenGeneration = 0L
    private var inputProcessor: InputAdapter? = null

    // -------------------------------------------------------------------------
    // GL resources — MUST be created in show() after the GL context is ready.
    // Creating them as class-level properties or in init {} causes an immediate
    // crash because OpenGL is not yet initialised at that point.
    // -------------------------------------------------------------------------
    private lateinit var camera: OrthographicCamera
    private lateinit var uiCamera: OrthographicCamera
    private lateinit var shapes: ShapeRenderer
    private lateinit var batch: SpriteBatch
    private lateinit var font: BitmapFont

    // Colours are plain data; they are safe to create here.
    private val background = Color(0.035f, 0.047f, 0.078f, 1f)
    private val gridLine = Color(0.12f, 0.17f, 0.25f, 1f)
    private val cyan = Color(0f, 0.96f, 1f, 1f)
    private val green = Color(0f, 0.9f, 0.46f, 1f)
    private val red = Color(1f, 0.16f, 0.37f, 1f)
    private val amber = Color(1f, 0.57f, 0f, 1f)
    private val obstacle = Color(0.19f, 0.25f, 0.36f, 1f)

    private var boardLeft = 0f
    private var boardBottom = 0f
    private var cell = 0f
    private var touchStartX = 0f
    private var touchStartY = 0f
    private var activePointer = -1
    private var radialPointer = -1
    private var radialStartX = 0f
    private var radialStartY = 0f
    private var radialEndX = 0f
    private var radialEndY = 0f
    private val uiScale: Float
        get() = (minOf(Gdx.graphics.width, Gdx.graphics.height) / 400f).coerceIn(0.85f, 2.4f)
    private val radialRadius: Float
        get() = 104f * radialSize.radiusScale * uiScale
    private val radialAlpha = radialOpacity.coerceIn(0.25f, 1f)
    private val radialThreshold: Float
        get() = 34f * radialSize.radiusScale * uiScale
    private var worldCellSize = 64f

    // -------------------------------------------------------------------------
    // show() — called by libGDX once the GL context is ready.
    // All GL object creation and input processor registration happen here.
    // -------------------------------------------------------------------------
    override fun show() {
        screenGeneration += 1L
        screenVisible = true
        resetPointerState()
        DiagnosticLog.info("Screen.show entered; GL available=${Gdx.gl != null}; graphics=${Gdx.graphics.width}x${Gdx.graphics.height}")

        // Create GL resources only now that the context is guaranteed to be ready.
        DiagnosticLog.info("GL init: creating OrthographicCamera")
        camera = OrthographicCamera()
        uiCamera = OrthographicCamera()
        DiagnosticLog.info("GL init: creating ShapeRenderer")
        shapes = ShapeRenderer()
        DiagnosticLog.info("GL init: creating SpriteBatch")
        batch = SpriteBatch()
        DiagnosticLog.info("GL init: creating BitmapFont")
        font = BitmapFont()
        DiagnosticLog.info("GL init: all rendering resources created")

        // Start coroutines that keep the state snapshot current and drive the
        // simulation clock. Using Dispatchers.Default to stay off the GL thread;
        // writes back to 'state' via Gdx.app.postRunnable so they are safely
        // consumed on the render thread.
        val exceptionHandler = CoroutineExceptionHandler { _, failure ->
            DiagnosticLog.error("libGDX coroutine failed", failure)
        }
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + exceptionHandler)
        scope = newScope
        val showGeneration = screenGeneration

        newScope.launch {
            DiagnosticLog.info("State collector started")
            session.state.collect { newState ->
                // Post state update to the GL/render thread.
                Gdx.app.postRunnable {
                    if (screenVisible && screenGeneration == showGeneration) {
                        state = newState
                    }
                }
            }
        }

        // Dedicated 16 ms simulation clock — matches the Compose host's loop cadence.
        newScope.launch {
            DiagnosticLog.info("Simulation clock coroutine started")
            while (isActive) {
                session.stepClock()
                kotlinx.coroutines.delay(16L)
            }
        }

        // Register the input processor here, not in init{}, because Gdx.input
        // is only guaranteed to be valid after show() is called.
        DiagnosticLog.info("Registering libGDX input processor")
        val processor = object : InputAdapter() {
            override fun touchDown(screenX: Int, screenY: Int, pointer: Int, button: Int): Boolean {
                if (activePointer != -1) return true
                activePointer = pointer
                touchStartX = screenX.toFloat()
                touchStartY = screenY.toFloat()
                val height = Gdx.graphics.height.toFloat()
                val uiY = height - screenY.toFloat()
                val radialCenter = radialCenter()
                val inRadialArea = screenX.toFloat() >= radialCenter.first - radialRadius * 1.35f &&
                    screenX.toFloat() <= radialCenter.first + radialRadius * 1.35f &&
                    uiY >= radialCenter.second - radialRadius * 1.35f &&
                    uiY <= radialCenter.second + radialRadius * 1.35f
                if (inRadialArea) {
                    radialPointer = pointer
                    // Measure the gesture from the actual touch-down position.
                    // Using the controller center here makes a stationary tap
                    // near the edge look like a directional drag.
                    radialStartX = screenX.toFloat()
                    radialStartY = uiY
                    radialEndX = radialStartX
                    radialEndY = radialStartY
                }
                return true
            }

            override fun touchDragged(screenX: Int, screenY: Int, pointer: Int): Boolean {
                if (pointer == radialPointer) {
                    radialEndX = screenX.toFloat()
                    radialEndY = Gdx.graphics.height - screenY.toFloat()
                }
                return true
            }

            override fun touchCancelled(
                screenX: Int,
                screenY: Int,
                pointer: Int,
                button: Int,
            ): Boolean {
                if (pointer == activePointer) resetPointerState()
                return true
            }

            override fun touchUp(screenX: Int, screenY: Int, pointer: Int, button: Int): Boolean {
                if (pointer != activePointer) return true
                activePointer = -1
                val dx = screenX - touchStartX
                val dy = touchStartY - screenY
                val snapshot = state
                val wasRadial = pointer == radialPointer
                val rx = screenX - radialStartX
                val ry = (Gdx.graphics.height - screenY.toFloat()) - radialStartY
                resetPointerState()
                if (snapshot == null) return true
                val uiY = Gdx.graphics.height - screenY.toFloat()

                if (wasRadial) {
                    if (snapshot.phase == GamePhase.READY || snapshot.phase == GamePhase.PLAYING) {
                        if (rx * rx + ry * ry >= radialThreshold * radialThreshold) {
                            val direction = if (kotlin.math.abs(rx) >= kotlin.math.abs(ry)) {
                                if (rx > 0f) Direction.RIGHT else Direction.LEFT
                            } else {
                                if (ry > 0f) Direction.UP else Direction.DOWN
                            }
                            if (snapshot.phase == GamePhase.READY) session.start()
                            session.dispatchCommand(GridHunterCommand.Move(direction))
                        }
                    }
                    return true
                }

                val swipeThreshold = 24f * uiScale
                val isSwipe = dx * dx + dy * dy >= swipeThreshold * swipeThreshold
                if (!isSwipe) {
                    if (snapshot.phase == GamePhase.PLAYING && isInside(
                            screenX.toFloat(), uiY, pauseButtonBounds()
                        )
                    ) {
                        session.pause()
                        return true
                    }
                    if (snapshot.phase == GamePhase.PAUSED) {
                        when {
                            isInside(screenX.toFloat(), uiY, primaryButtonBounds()) -> session.resume()
                            isInside(screenX.toFloat(), uiY, secondaryButtonBounds()) ->
                                session.reset(gameConfig())
                            isInside(screenX.toFloat(), uiY, tertiaryButtonBounds()) -> onExit()
                        }
                        return true
                    }
                    if (snapshot.phase == GamePhase.GAME_OVER || snapshot.phase == GamePhase.VICTORY) {
                        when {
                            isInside(screenX.toFloat(), uiY, primaryButtonBounds()) ->
                                session.reset(gameConfig())
                            isInside(screenX.toFloat(), uiY, secondaryButtonBounds()) -> onExit()
                        }
                        return true
                    }
                    // A plain tap must not start a run: READY explicitly asks for
                    // a radial drag, while swipe remains the alternative gesture.
                    return true
                }

                if (snapshot.phase != GamePhase.READY && snapshot.phase != GamePhase.PLAYING) return true
                val direction = if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                    if (dx > 0f) Direction.RIGHT else Direction.LEFT
                } else {
                    if (dy > 0f) Direction.UP else Direction.DOWN
                }
                if (snapshot.phase == GamePhase.READY) session.start()
                session.dispatchCommand(GridHunterCommand.Move(direction))
                return true
            }
        }
        inputProcessor = processor
        Gdx.input.inputProcessor = processor
        DiagnosticLog.info("Screen.show completed successfully")
    }

    private var firstFrameLogged = false

    // -------------------------------------------------------------------------
    // render() — called on the GL thread; all GL objects are ready.
    // -------------------------------------------------------------------------
    override fun render(delta: Float) {
        if (!firstFrameLogged) {
            firstFrameLogged = true
            DiagnosticLog.info("First render frame entered; delta=$delta")
        }
        val snapshot = state ?: return
        Gdx.gl.glEnable(GL20.GL_BLEND)
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA)
        Gdx.gl.glClearColor(background.r, background.g, background.b, 1f)
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT)
        val width = Gdx.graphics.width.toFloat()
        val height = Gdx.graphics.height.toFloat()
        camera.setToOrtho(false, width, height)
        worldCellSize = minOf(width / 12f, height / 16f).coerceIn(48f, 120f)
        val worldWidth = snapshot.bounds.width * worldCellSize
        val worldHeight = snapshot.bounds.height * worldCellSize
        val boardWidth = worldWidth
        val boardHeight = worldHeight
        val playerWorldX = (snapshot.player.position.x + 0.5f) * worldCellSize
        val playerWorldY = (snapshot.bounds.height - snapshot.player.position.y - 0.5f) * worldCellSize
        val halfW = width / 2f
        val halfH = height / 2f
        camera.position.set(
            playerWorldX.coerceIn(minOf(halfW, worldWidth / 2f), maxOf(halfW, worldWidth - halfW)),
            playerWorldY.coerceIn(minOf(halfH, worldHeight / 2f), maxOf(halfH, worldHeight - halfH)),
            0f
        )
        camera.update()
        uiCamera.setToOrtho(false, width, height)
        cell = worldCellSize
        boardLeft = 0f
        boardBottom = 0f

        shapes.projectionMatrix = camera.combined
        shapes.begin(ShapeRenderer.ShapeType.Filled)
        shapes.color = Color(0.045f, 0.065f, 0.1f, 1f)
        shapes.rect(boardLeft, boardBottom, boardWidth, boardHeight)
        snapshot.obstacles.forEach { drawCell(it, obstacle, 0.1f, snapshot.bounds.height) }
        drawCell(snapshot.exitPosition, green, 0.18f, snapshot.bounds.height)
        snapshot.enemies.forEach { enemy ->
            drawCell(enemy.position, if (enemy.role == EnemyRole.INTERCEPTOR) amber else red, 0.17f, snapshot.bounds.height)
        }
        drawCell(snapshot.player.position, cyan, 0.17f, snapshot.bounds.height)
        shapes.end()

        shapes.begin(ShapeRenderer.ShapeType.Line)
        shapes.color = gridLine
        for (index in 0..snapshot.bounds.width) {
            val x = boardLeft + index * cell
            shapes.line(x, boardBottom, x, boardBottom + boardHeight)
        }
        for (index in 0..snapshot.bounds.height) {
            val y = boardBottom + index * cell
            shapes.line(boardLeft, y, boardLeft + boardWidth, y)
        }
        shapes.color = cyan
        shapes.rect(boardLeft, boardBottom, boardWidth, boardHeight)
        shapes.end()

        batch.projectionMatrix = uiCamera.combined
        batch.begin()
        font.color = Color.WHITE
        font.data.setScale(1.25f * uiScale)
        val hudLeft = maxOf(20f * uiScale, Gdx.graphics.safeInsetLeft + 20f * uiScale)
        val hudTop = maxOf(28f * uiScale, Gdx.graphics.safeInsetTop + 28f * uiScale)
        font.draw(batch, "GRID HUNTER  ·  ${snapshot.config.difficulty}", hudLeft, height - hudTop)
        font.data.setScale(0.9f * uiScale)
        font.draw(batch, "MOVES ${snapshot.moveCount}     EXITS ${snapshot.exitsReached}", hudLeft, height - hudTop - 26f * uiScale)
        val hint = when (snapshot.phase) {
            GamePhase.READY -> "DRAG THE RADIAL CONTROL TO START"
            GamePhase.PLAYING -> "DRAG TO MOVE  ·  SWIPE ALSO WORKS"
            else -> "GRID HUNTER"
        }
        val hintY = maxOf(
            Gdx.graphics.safeInsetBottom + 24f * uiScale,
            radialCenter().second + radialRadius + 24f * uiScale
        ).coerceAtMost(height - Gdx.graphics.safeInsetTop - 24f * uiScale)
        font.draw(
            batch,
            hint,
            maxOf(20f * uiScale, Gdx.graphics.safeInsetLeft + 20f * uiScale),
            hintY
        )
        batch.end()
        if (snapshot.phase == GamePhase.PLAYING) {
            drawButtonLabel("Ⅱ  PAUSE", pauseButtonBounds(), cyan)
        }
        drawRadialController(snapshot.phase)
        if (snapshot.config.difficulty == Difficulty.EASY || snapshot.config.difficulty == Difficulty.MEDIUM) {
            drawExitDirectionHint(snapshot)
        }

        if (snapshot.phase == GamePhase.PAUSED ||
            snapshot.phase == GamePhase.GAME_OVER ||
            snapshot.phase == GamePhase.VICTORY
        ) {
            drawPhaseOverlay(snapshot.phase, width, height)
        }
    }

    private fun resetPointerState() {
        activePointer = -1
        radialPointer = -1
        radialStartX = 0f
        radialStartY = 0f
        radialEndX = 0f
        radialEndY = 0f
        touchStartX = 0f
        touchStartY = 0f
    }

    private fun gameConfig() = GridHunterConfig.forDifficulty(difficulty)
        .copy(bounds = com.minigames.core.models.GridBounds(48, 48))

    private fun radialCenter(): Pair<Float, Float> {
        val width = Gdx.graphics.width.toFloat()
        val height = Gdx.graphics.height.toFloat()
        val edgeInset = radialRadius + 38f * uiScale
        val safeLeft = Gdx.graphics.safeInsetLeft + radialRadius
        val safeRight = width - Gdx.graphics.safeInsetRight - radialRadius
        val preferredX = if (radialSide == RadialControllerSide.LEFT) {
            maxOf(edgeInset, Gdx.graphics.safeInsetLeft + edgeInset)
        } else {
            width - maxOf(edgeInset, Gdx.graphics.safeInsetRight + edgeInset)
        }
        val centerX = if (safeLeft <= safeRight) {
            preferredX.coerceIn(safeLeft, safeRight)
        } else {
            width / 2f
        }
        val safeBottom = Gdx.graphics.safeInsetBottom + radialRadius
        val safeTop = height - Gdx.graphics.safeInsetTop - radialRadius
        val centerY = if (safeBottom <= safeTop) {
            (height * 0.28f).coerceIn(safeBottom, safeTop)
        } else {
            height / 2f
        }
        return centerX to centerY
    }

    private fun drawRadialController(phase: GamePhase) {
        if (phase != GamePhase.READY && phase != GamePhase.PLAYING) return
        val (cx, cy) = radialCenter()
        shapes.projectionMatrix = uiCamera.combined
        shapes.begin(ShapeRenderer.ShapeType.Filled)
        shapes.color = Color(0.02f, 0.12f, 0.18f, 0.62f * radialAlpha)
        shapes.circle(cx, cy, radialRadius)
        shapes.color = Color(0f, 0.86f, 0.96f, 0.75f * radialAlpha)
        shapes.circle(cx, cy, 5f * uiScale)
        shapes.end()
        shapes.begin(ShapeRenderer.ShapeType.Line)
        shapes.color = Color(0.25f, 0.88f, 1f, 0.7f * radialAlpha)
        shapes.circle(cx, cy, radialRadius)
        val controlScale = radialRadius / 104f
        val axis = 58f * controlScale
        shapes.line(cx - axis, cy, cx + axis, cy)
        shapes.line(cx, cy - axis, cx, cy + axis)
        if (radialPointer != -1) {
            val dragX = radialEndX
            val dragY = radialEndY
            shapes.color = Color(0.55f, 1f, 1f, 0.95f * radialAlpha)
            shapes.line(cx, cy, dragX, dragY)
            shapes.circle(dragX, dragY, 11f * controlScale)
        }
        shapes.end()
        batch.projectionMatrix = uiCamera.combined
        batch.begin()
        font.color = Color(0.72f, 0.92f, 1f, 0.9f * radialAlpha)
        val controlScale = radialRadius / 104f
        font.data.setScale(1.15f * controlScale)
        font.draw(batch, "↑", cx - 5f * controlScale, cy + 72f * controlScale)
        font.draw(batch, "↓", cx - 5f * controlScale, cy - 60f * controlScale)
        font.draw(batch, "←", cx - 72f * controlScale, cy + 5f * controlScale)
        font.draw(batch, "→", cx + 60f * controlScale, cy + 5f * controlScale)
        batch.end()
    }

    private fun drawExitDirectionHint(snapshot: GridHunterState) {
        val dx = snapshot.exitPosition.x - snapshot.player.position.x
        val dy = snapshot.exitPosition.y - snapshot.player.position.y
        val distance = kotlin.math.abs(dx) + kotlin.math.abs(dy)
        val maxDistance = (snapshot.bounds.width + snapshot.bounds.height).coerceAtLeast(1).toFloat()
        val proximity = (1f - distance / maxDistance).coerceIn(0f, 1f)
        val baseAlpha = if (snapshot.config.difficulty == Difficulty.EASY) 0.18f else 0.08f
        val strength = if (snapshot.config.difficulty == Difficulty.EASY) 0.68f else 0.30f
        val alpha = baseAlpha + strength * proximity
        val pulse = 0.78f + 0.22f * kotlin.math.sin(snapshot.elapsedPlayTimeMs / 260.0).toFloat()
        val label = when {
            kotlin.math.abs(dx) > kotlin.math.abs(dy) && dx > 0 -> "EXIT  →"
            kotlin.math.abs(dx) > kotlin.math.abs(dy) -> "←  EXIT"
            dy > 0 -> "EXIT  ↓"
            else -> "EXIT  ↑"
        }
        batch.projectionMatrix = uiCamera.combined
        batch.begin()
        font.color = Color(0.35f, 1f, 0.62f, alpha * pulse)
        font.data.setScale((if (distance < 5) 1.2f else 0.95f) * uiScale)
        font.draw(batch, label, 22f * uiScale, Gdx.graphics.height * 0.48f)
        batch.end()
    }

    private data class UiBounds(val x: Float, val y: Float, val width: Float, val height: Float)

    private fun pauseButtonBounds() = UiBounds(
        x = Gdx.graphics.width - maxOf(132f * uiScale, Gdx.graphics.safeInsetRight + 132f * uiScale),
        y = Gdx.graphics.height - maxOf(58f * uiScale, Gdx.graphics.safeInsetTop + 58f * uiScale),
        width = 112f * uiScale,
        height = 38f * uiScale,
    )

    private fun dialogCenter(): Pair<Float, Float> {
        val width = Gdx.graphics.width.toFloat()
        val height = Gdx.graphics.height.toFloat()
        val left = Gdx.graphics.safeInsetLeft + 12f * uiScale
        val right = width - Gdx.graphics.safeInsetRight - 12f * uiScale
        val bottom = Gdx.graphics.safeInsetBottom + 12f * uiScale
        val top = height - Gdx.graphics.safeInsetTop - 12f * uiScale
        return ((left + right) / 2f) to ((bottom + top) / 2f)
    }

    private fun primaryButtonBounds(): UiBounds {
        val (cx, cy) = dialogCenter()
        return UiBounds(cx - 92f * uiScale, cy - 8f * uiScale, 184f * uiScale, 44f * uiScale)
    }

    private fun secondaryButtonBounds(): UiBounds {
        val (cx, cy) = dialogCenter()
        return UiBounds(cx - 92f * uiScale, cy - 62f * uiScale, 184f * uiScale, 44f * uiScale)
    }

    private fun tertiaryButtonBounds(): UiBounds {
        val (cx, cy) = dialogCenter()
        return UiBounds(cx - 92f * uiScale, cy - 116f * uiScale, 184f * uiScale, 44f * uiScale)
    }

    private fun isInside(x: Float, y: Float, bounds: UiBounds) =
        x >= bounds.x && x <= bounds.x + bounds.width &&
            y >= bounds.y && y <= bounds.y + bounds.height

    private fun drawButtonLabel(label: String, bounds: UiBounds, color: Color) {
        shapes.projectionMatrix = uiCamera.combined
        shapes.begin(ShapeRenderer.ShapeType.Filled)
        shapes.color = color.cpy().also { it.a = 0.18f }
        shapes.rect(bounds.x, bounds.y, bounds.width, bounds.height)
        shapes.end()
        batch.projectionMatrix = uiCamera.combined
        batch.begin()
        font.color = color
        font.data.setScale(1f * uiScale)
        font.draw(batch, label, bounds.x + 18f * uiScale, bounds.y + 27f * uiScale)
        font.color = Color.WHITE
        batch.end()
    }

    private fun drawPhaseOverlay(phase: GamePhase, width: Float, height: Float) {
        val safeLeft = Gdx.graphics.safeInsetLeft + 12f * uiScale
        val safeRight = width - Gdx.graphics.safeInsetRight - 12f * uiScale
        val safeBottom = Gdx.graphics.safeInsetBottom + 12f * uiScale
        val safeTop = height - Gdx.graphics.safeInsetTop - 12f * uiScale
        val safeWidth = (safeRight - safeLeft).coerceAtLeast(184f * uiScale)
        val safeHeight = (safeTop - safeBottom).coerceAtLeast(184f * uiScale)
        val panelWidth = minOf(safeWidth, 300f * uiScale)
        val desiredPanelHeight = (if (phase == GamePhase.PAUSED) 232f else 184f) * uiScale
        val panelHeight = minOf(safeHeight, desiredPanelHeight)
        val (dialogCenterX, dialogCenterY) = dialogCenter()
        val panelX = dialogCenterX - panelWidth / 2f
        val panelY = dialogCenterY - panelHeight / 2f
        val compactDialog = panelHeight < desiredPanelHeight || panelWidth < 240f * uiScale
        shapes.projectionMatrix = uiCamera.combined
        shapes.begin(ShapeRenderer.ShapeType.Filled)
        shapes.color = Color(0.008f, 0.016f, 0.03f, 0.94f)
        shapes.rect(panelX, panelY, panelWidth, panelHeight)
        shapes.color = when (phase) {
            GamePhase.PAUSED -> amber
            GamePhase.GAME_OVER -> red
            else -> green
        }
        shapes.rect(panelX, panelY + panelHeight - 3f * uiScale, panelWidth, 3f * uiScale)
        shapes.end()

        batch.projectionMatrix = uiCamera.combined
        batch.begin()
        font.color = when (phase) {
            GamePhase.PAUSED -> amber
            GamePhase.GAME_OVER -> red
            else -> green
        }
        font.data.setScale((if (compactDialog) 1.25f else 1.55f) * uiScale)
        val title = when (phase) {
            GamePhase.PAUSED -> "PAUSED"
            GamePhase.GAME_OVER -> "CAUGHT"
            else -> "VICTORY"
        }
        val textLeft = panelX + 18f * uiScale
        val titleY = panelY + panelHeight - 28f * uiScale
        font.draw(batch, title, textLeft, titleY)
        font.color = Color.WHITE
        font.data.setScale((if (compactDialog) 0.72f else 0.85f) * uiScale)
        val subtitle = when (phase) {
            GamePhase.PAUSED -> "Game clock is stopped"
            GamePhase.GAME_OVER -> "The hunters caught you"
            else -> "Exit reached"
        }
        font.draw(batch, subtitle, textLeft, titleY - 30f * uiScale)
        batch.end()

        drawButtonLabel(
            if (phase == GamePhase.PAUSED) "▶  RESUME" else "↻  PLAY AGAIN",
            primaryButtonBounds(),
            cyan,
        )
        if (phase == GamePhase.PAUSED) {
            drawButtonLabel("↻  RESTART", secondaryButtonBounds(), amber)
            drawButtonLabel("MAIN MENU", tertiaryButtonBounds(), Color.WHITE)
        } else {
            drawButtonLabel("MAIN MENU", secondaryButtonBounds(), Color.WHITE)
        }
    }

    private fun drawCell(
        point: GridPoint,
        color: Color,
        insetRatio: Float,
        boardHeight: Int,
    ) {
        if (point.x < 0 || point.y !in 0 until boardHeight) return
        val inset = cell * insetRatio
        val x = boardLeft + point.x * cell + inset
        val y = boardBottom + ((boardHeight - point.y - 1) * cell) + inset
        shapes.color = color
        shapes.rect(x, y, cell - inset * 2f, cell - inset * 2f)
    }

    // -------------------------------------------------------------------------
    // Lifecycle
    // -------------------------------------------------------------------------

    override fun pause() {
        DiagnosticLog.info("Screen.pause called")
        resetPointerState()
        session.onHostBackgrounded()
    }

    override fun resume() {
        DiagnosticLog.info("Screen.resume called")
        resetPointerState()
        session.onHostForegrounded()
    }

    override fun hide() {
        DiagnosticLog.info("Screen.hide called")
        screenVisible = false
        screenGeneration += 1L
        resetPointerState()
        scope?.cancel()
        scope = null
        if (Gdx.input.inputProcessor === inputProcessor) {
            Gdx.input.inputProcessor = null
        }
        inputProcessor = null
    }

    override fun dispose() {
        DiagnosticLog.info("Screen.dispose called")
        // Invalidate queued collector callbacks even if dispose() is called directly.
        screenVisible = false
        screenGeneration += 1L
        resetPointerState()
        scope?.cancel()
        scope = null
        if (Gdx.input.inputProcessor === inputProcessor) {
            Gdx.input.inputProcessor = null
        }
        inputProcessor = null
        if (::shapes.isInitialized) shapes.dispose()
        if (::batch.isInitialized) batch.dispose()
        if (::font.isInitialized) font.dispose()
    }
}
