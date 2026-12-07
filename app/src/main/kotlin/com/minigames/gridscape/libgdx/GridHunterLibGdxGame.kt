package com.minigames.gridscape.libgdx

import android.util.Log
import com.badlogic.gdx.Game
import com.badlogic.gdx.Gdx
import com.badlogic.gdx.InputAdapter
import com.badlogic.gdx.ScreenAdapter
import com.badlogic.gdx.graphics.Color
import com.badlogic.gdx.graphics.GL20
import com.badlogic.gdx.graphics.Pixmap
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.glutils.ShaderProgram
import com.badlogic.gdx.graphics.OrthographicCamera
import com.badlogic.gdx.graphics.g2d.BitmapFont
import com.badlogic.gdx.graphics.g2d.SpriteBatch
import com.badlogic.gdx.graphics.glutils.ShapeRenderer
import com.minigames.core.engine.GameSession
import com.minigames.core.input.ControlMode
import com.minigames.core.input.SwipeDirectionResolver
import com.minigames.gridscape.diagnostics.DiagnosticLog
import com.minigames.core.models.Difficulty
import com.minigames.core.models.Direction
import com.minigames.core.models.GamePhase
import com.minigames.core.models.GridPoint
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val TAG = "GridHunterLibGdx"

private const val ENERGY_VERTEX_SHADER = """
attribute vec4 a_position;
attribute vec4 a_color;
attribute vec2 a_texCoord0;
uniform mat4 u_projTrans;
varying vec4 v_color;
varying vec2 v_texCoords;
void main() {
    v_color = a_color;
    v_texCoords = a_texCoord0;
    gl_Position = u_projTrans * a_position;
}
"""

private const val ENERGY_FRAGMENT_SHADER = """
#ifdef GL_ES
precision mediump float;
#endif
uniform sampler2D u_texture;
uniform float u_time;
uniform float u_style;
uniform vec4 u_energyColor;
varying vec4 v_color;
varying vec2 v_texCoords;

void main() {
    vec2 uv = v_texCoords;
    vec2 p = (uv - 0.5) * 2.0;
    float radius = length(p);
    float angle = atan(p.y, p.x);

    float speed = u_style < 0.5 ? 1.0 : (u_style < 1.5 ? 1.65 : 2.35);
    float frequency = u_style < 0.5 ? 1.0 : (u_style < 1.5 ? 1.45 : 2.0);

    float flowA = sin((uv.x * 5.0 + uv.y * 3.2) * 6.0 * frequency + u_time * speed * 1.7);
    float flowB = cos((uv.x * 3.8 - uv.y * 6.1) * 5.0 * frequency - u_time * speed * 1.25);
    float spiral = sin(radius * 19.0 * frequency - angle * (u_style < 0.5 ? 2.0 : 4.0) - u_time * speed * 2.4);
    float turbulence = flowA * 0.34 + flowB * 0.31 + spiral * 0.35;

    float bands = 0.5 + 0.5 * sin(turbulence * 5.5 + radius * 8.0 - u_time * speed);
    float wisps = smoothstep(0.38, 0.88, bands);
    float core = exp(-radius * radius * (u_style < 0.5 ? 3.8 : 2.6));
    float energy = clamp(0.22 + wisps * 0.62 + core * 0.38, 0.0, 1.0);

    if (u_style > 1.5) {
        float sparks = pow(max(0.0, sin((uv.x * 13.0 + uv.y * 9.0) * 8.0 - u_time * 7.0)), 9.0);
        energy = clamp(energy + sparks * 0.55, 0.0, 1.0);
    }

    float edge = 1.0 - smoothstep(0.88, 1.0, max(abs(p.x), abs(p.y)));
    float alpha = energy * edge;
    vec3 base = u_energyColor.rgb;
    vec3 bright = mix(base * 0.48, vec3(1.0), clamp(core * 0.55 + wisps * 0.35, 0.0, 0.85));
    vec3 color = mix(base, bright, clamp(0.25 + wisps * 0.55 + core * 0.2, 0.0, 1.0));
    gl_FragColor = vec4(color, alpha) * texture2D(u_texture, uv) * v_color;
}
"""


class GridHunterLibGdxGame(
    private val difficulty: Difficulty,
    private val controlMode: ControlMode,
    private val onExit: () -> Unit,
) : Game() {

    override fun create() {
        DiagnosticLog.info("libGDX Game.create entered; difficulty=$difficulty")
        setScreen(GridHunterPrototypeScreen(difficulty, controlMode, onExit))
        DiagnosticLog.info("libGDX Game.create completed; screen installed")
    }

    override fun dispose() {
        Log.d(TAG, "Game.dispose()")
        super.dispose()
    }
}

private class GridHunterPrototypeScreen(
    private val difficulty: Difficulty,
    private val controlMode: ControlMode,
    private val onExit: () -> Unit,
) : ScreenAdapter() {

    // -------------------------------------------------------------------------
    // Game state — read on the render thread, written by coroutines via
    // Gdx.app.postRunnable so all mutations happen on the GL thread.
    // -------------------------------------------------------------------------
    private val session = GameSession(
        engine = GridHunterEngine(),
        initialConfig = GridHunterConfig.forDifficulty(difficulty),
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
    private lateinit var energyTexture: Texture
    private var energyShader: ShaderProgram? = null
    private var animationTime = 0f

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
    private var worldCellSize = 64f
    private val uiScale: Float
        get() = (minOf(Gdx.graphics.width, Gdx.graphics.height) / 400f).coerceIn(0.85f, 2.4f)
    private var activePointer = -1
    private var touchStartX = 0f
    private var touchStartY = 0f
    private var heldDpadDirection: Direction? = null
    private var dpadRepeatElapsed = 0f

    // -------------------------------------------------------------------------
    // show() — called by libGDX once the GL context is ready.
    // All GL object creation and input processor registration happen here.
    // -------------------------------------------------------------------------
    override fun show() {
        screenGeneration += 1L
        screenVisible = true
        resetInputState()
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
        DiagnosticLog.info("GL init: creating energy texture and shader")
        val pixel = Pixmap(1, 1, Pixmap.Format.RGBA8888)
        pixel.setColor(Color.WHITE)
        pixel.fill()
        energyTexture = Texture(pixel)
        pixel.dispose()
        val compiledEnergyShader = ShaderProgram(ENERGY_VERTEX_SHADER, ENERGY_FRAGMENT_SHADER)
        if (compiledEnergyShader.isCompiled) {
            energyShader = compiledEnergyShader
        } else {
            DiagnosticLog.error("Energy shader compilation failed: ${compiledEnergyShader.log}")
            compiledEnergyShader.dispose()
            energyShader = null
        }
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

        // Suspend instead of polling while the session is not playing.
        newScope.launch {
            DiagnosticLog.info("Simulation clock coroutine started")
            while (isActive) {
                session.state.first { it.phase == GamePhase.PLAYING }
                while (isActive && session.state.value.phase == GamePhase.PLAYING) {
                    session.stepClock()
                    kotlinx.coroutines.delay(16L)
                }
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
                val uiY = Gdx.graphics.height - screenY.toFloat()
                val snapshot = state
                val direction = if (
                    controlMode != ControlMode.SWIPE &&
                    snapshot != null &&
                    (snapshot.phase == GamePhase.READY || snapshot.phase == GamePhase.PLAYING)
                ) dpadDirectionAt(screenX.toFloat(), uiY) else null
                heldDpadDirection = direction
                dpadRepeatElapsed = 0f
                if (direction != null) dispatchDirection(direction)
                return true
            }
            override fun touchDragged(screenX: Int, screenY: Int, pointer: Int): Boolean = true
            override fun touchCancelled(screenX: Int, screenY: Int, pointer: Int, button: Int): Boolean {
                if (pointer == activePointer) resetInputState()
                return true
            }
            override fun touchUp(screenX: Int, screenY: Int, pointer: Int, button: Int): Boolean {
                if (pointer != activePointer) return true
                val startX = touchStartX
                val startY = touchStartY
                val wasDpad = heldDpadDirection != null
                resetInputState()
                val snapshot = state ?: return true
                val uiY = Gdx.graphics.height - screenY.toFloat()
                if (wasDpad) return true
                val dx = screenX - startX
                val dy = screenY - startY
                val swipeThreshold = 24f * uiScale
                val isSwipe = dx * dx + dy * dy >= swipeThreshold * swipeThreshold
                if (controlMode != ControlMode.DPAD && isSwipe &&
                    isInsideBoard(startX, Gdx.graphics.height - startY)
                ) {
                    SwipeDirectionResolver.resolve(dx, dy, swipeThreshold)?.let(::dispatchDirection)
                    return true
                }
                if (!isSwipe) {
                    if (snapshot.phase == GamePhase.PLAYING &&
                        isInside(screenX.toFloat(), uiY, pauseButtonBounds())
                    ) {
                        session.pause()
                        return true
                    }
                    if (snapshot.phase == GamePhase.PAUSED) {
                        when {
                            isInside(screenX.toFloat(), uiY, primaryButtonBounds()) -> session.resume()
                            isInside(screenX.toFloat(), uiY, secondaryButtonBounds()) -> session.reset(gameConfig())
                            isInside(screenX.toFloat(), uiY, tertiaryButtonBounds()) -> onExit()
                        }
                        return true
                    }
                    if (snapshot.phase == GamePhase.GAME_OVER || snapshot.phase == GamePhase.VICTORY) {
                        when {
                            isInside(screenX.toFloat(), uiY, primaryButtonBounds()) -> session.reset(gameConfig())
                            isInside(screenX.toFloat(), uiY, secondaryButtonBounds()) -> onExit()
                        }
                    }
                }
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
        animationTime += delta.coerceAtLeast(0f)
        updateDpadMovement(delta)
        Gdx.gl.glEnable(GL20.GL_BLEND)
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA)
        Gdx.gl.glClearColor(background.r, background.g, background.b, 1f)
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT)
        val width = Gdx.graphics.width.toFloat()
        val height = Gdx.graphics.height.toFloat()
        camera.setToOrtho(false, width, height)
        worldCellSize = minOf(width / snapshot.bounds.width, height / snapshot.bounds.height)
        val boardWidth = snapshot.bounds.width * worldCellSize
        val boardHeight = snapshot.bounds.height * worldCellSize
        camera.position.set(width / 2f, height / 2f, 0f)
        camera.update()
        uiCamera.setToOrtho(false, width, height)
        cell = worldCellSize
        boardLeft = (width - boardWidth) / 2f
        boardBottom = (height - boardHeight) / 2f

        shapes.projectionMatrix = camera.combined
        shapes.begin(ShapeRenderer.ShapeType.Filled)
        shapes.color = Color(0.045f, 0.065f, 0.1f, 1f)
        shapes.rect(boardLeft, boardBottom, boardWidth, boardHeight)
        snapshot.obstacles.forEach { drawCell(it, obstacle, 0.1f, snapshot.bounds.height) }
        drawCell(snapshot.exitPosition, green, 0.18f, snapshot.bounds.height)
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

        drawEnergyEntities(snapshot)

        batch.projectionMatrix = uiCamera.combined
        batch.begin()
        font.color = Color.WHITE
        font.data.setScale(1.25f * uiScale)
        val hudLeft = maxOf(20f * uiScale, Gdx.graphics.safeInsetLeft + 20f * uiScale)
        val hudTop = maxOf(28f * uiScale, Gdx.graphics.safeInsetTop + 28f * uiScale)
        font.draw(batch, "GRID HUNTER  |  ${snapshot.config.difficulty}", hudLeft, height - hudTop)
        font.data.setScale(0.9f * uiScale)
        font.draw(batch, "MOVES ${snapshot.moveCount}  |  EXITS ${snapshot.exitsReached}", hudLeft, height - hudTop - 26f * uiScale)
        val hint = when (controlMode) {
            ControlMode.DPAD -> "USE THE D-PAD TO MOVE"
            ControlMode.SWIPE -> "SWIPE THE BOARD TO MOVE"
            ControlMode.HYBRID -> "SWIPE OR USE THE D-PAD"
        }
        val hintBottomOffset = if (controlMode == ControlMode.SWIPE) 24f else 72f
        val hintY = (Gdx.graphics.safeInsetBottom + hintBottomOffset * uiScale)
            .coerceAtMost(height - Gdx.graphics.safeInsetTop - 24f * uiScale)
        font.draw(
            batch,
            hint,
            maxOf(20f * uiScale, Gdx.graphics.safeInsetLeft + 20f * uiScale),
            hintY
        )
        batch.end()
        if (snapshot.phase == GamePhase.PLAYING) {
            drawButtonLabel("||  PAUSE", pauseButtonBounds(), cyan)
        }
        drawDpad(snapshot.phase)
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

    private fun resetInputState() {
        activePointer = -1
        heldDpadDirection = null
        dpadRepeatElapsed = 0f
    }

    private fun dispatchDirection(direction: Direction) {
        val snapshot = state ?: return
        if (snapshot.phase != GamePhase.READY && snapshot.phase != GamePhase.PLAYING) return
        if (snapshot.phase == GamePhase.READY) session.start()
        session.dispatchCommand(GridHunterCommand.Move(direction))
    }

    private fun updateDpadMovement(delta: Float) {
        val direction = heldDpadDirection ?: return
        val snapshot = state
        if (activePointer == -1 || snapshot == null ||
            (snapshot.phase != GamePhase.READY && snapshot.phase != GamePhase.PLAYING)
        ) {
            heldDpadDirection = null
            dpadRepeatElapsed = 0f
            return
        }
        dpadRepeatElapsed += delta.coerceAtLeast(0f)
        while (dpadRepeatElapsed >= 0.14f) {
            dpadRepeatElapsed -= 0.14f
            dispatchDirection(direction)
        }
    }

    private fun isInsideBoard(x: Float, y: Float): Boolean {
        val snapshot = state ?: return false
        val boardWidth = snapshot.bounds.width * cell
        val boardHeight = snapshot.bounds.height * cell
        return x >= boardLeft && x <= boardLeft + boardWidth &&
            y >= boardBottom && y <= boardBottom + boardHeight
    }

    private fun dpadButtonBounds(direction: Direction): UiBounds {
        val size = 44f * uiScale
        val gap = 7f * uiScale
        val index = when (direction) {
            Direction.LEFT -> 0
            Direction.UP -> 1
            Direction.DOWN -> 2
            Direction.RIGHT -> 3
        }
        val totalWidth = size * 4f + gap * 3f
        val x = (Gdx.graphics.width - totalWidth) / 2f + index * (size + gap)
        val y = Gdx.graphics.safeInsetBottom + 14f * uiScale
        return UiBounds(x, y, size, size)
    }

    private fun dpadDirectionAt(x: Float, y: Float): Direction? =
        Direction.entries.firstOrNull { isInside(x, y, dpadButtonBounds(it)) }

    private fun drawDpad(phase: GamePhase) {
        if (controlMode == ControlMode.SWIPE ||
            (phase != GamePhase.READY && phase != GamePhase.PLAYING)
        ) return
        shapes.projectionMatrix = uiCamera.combined
        Gdx.gl.glEnable(GL20.GL_BLEND)
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA)
        shapes.begin(ShapeRenderer.ShapeType.Filled)
        Direction.entries.forEach { direction ->
            val bounds = dpadButtonBounds(direction)
            val pressed = heldDpadDirection == direction
            shapes.color = if (pressed) Color(0f, 0.86f, 0.96f, 0.42f)
                else Color(0.02f, 0.12f, 0.18f, 0.28f)
            shapes.rect(bounds.x, bounds.y, bounds.width, bounds.height)
            shapes.color = Color(0.55f, 0.94f, 1f, 0.95f)
            val inset = 11f * uiScale
            val left = bounds.x + inset
            val right = bounds.x + bounds.width - inset
            val bottom = bounds.y + inset
            val top = bounds.y + bounds.height - inset
            when (direction) {
                Direction.UP -> shapes.triangle((left + right) / 2f, top, left, bottom, right, bottom)
                Direction.DOWN -> shapes.triangle((left + right) / 2f, bottom, left, top, right, top)
                Direction.LEFT -> shapes.triangle(left, (bottom + top) / 2f, right, bottom, right, top)
                Direction.RIGHT -> shapes.triangle(right, (bottom + top) / 2f, left, bottom, left, top)
            }
        }
        shapes.end()
    }

    private fun drawEnergyEntities(snapshot: GridHunterState) {
        val shader = energyShader
        if (shader == null) {
            shapes.projectionMatrix = camera.combined
            shapes.begin(ShapeRenderer.ShapeType.Filled)
            snapshot.enemies.forEach { enemy ->
                drawCell(enemy.position, red, 0.17f, snapshot.bounds.height)
            }
            drawCell(snapshot.player.position, cyan, 0.17f, snapshot.bounds.height)
            shapes.end()
            return
        }

        batch.projectionMatrix = camera.combined
        batch.setShader(shader)
        batch.setColor(Color.WHITE)
        batch.begin()
        shader.setUniformf("u_time", animationTime)
        shader.setUniformi("u_texture", 0)

        fun drawEntity(point: GridPoint, color: Color, style: Float) {
            if (point.x < 0 || point.y !in 0 until snapshot.bounds.height) return
            val inset = cell * 0.17f
            val x = boardLeft + point.x * cell + inset
            val y = boardBottom + ((snapshot.bounds.height - point.y - 1) * cell) + inset
            shader.setUniformf("u_energyColor", color)
            shader.setUniformf("u_style", style)
            batch.draw(energyTexture, x, y, cell - inset * 2f, cell - inset * 2f)
            batch.flush()
        }

        drawEntity(snapshot.player.position, Color(0.12f, 0.88f, 1f, 1f), 0f)
        snapshot.enemies.forEach { enemy ->
            val style = if (enemy.role == EnemyRole.INTERCEPTOR) 2f else 1f
            val enemyColor = if (enemy.role == EnemyRole.INTERCEPTOR) {
                Color(1f, 0.19f, 0.12f, 1f)
            } else {
                Color(1f, 0.055f, 0.22f, 1f)
            }
            drawEntity(enemy.position, enemyColor, style)
        }
        batch.end()
        batch.setShader(null)
        batch.setColor(Color.WHITE)
    }

    private fun gameConfig() = GridHunterConfig.forDifficulty(difficulty)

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
            kotlin.math.abs(dx) > kotlin.math.abs(dy) && dx > 0 -> "EXIT  >"
            kotlin.math.abs(dx) > kotlin.math.abs(dy) -> "<  EXIT"
            dy > 0 -> "EXIT  v"
            else -> "EXIT  ^"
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

    private fun enableShapeBlending() {
        Gdx.gl.glEnable(GL20.GL_BLEND)
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA)
    }

    private fun drawButtonLabel(label: String, bounds: UiBounds, color: Color) {
        shapes.projectionMatrix = uiCamera.combined
        enableShapeBlending()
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
        // Leave room for the title/subtitle and keep every action inside the panel.
        val desiredPanelHeight = (if (phase == GamePhase.PAUSED) 280f else 230f) * uiScale
        val panelHeight = minOf(safeHeight, desiredPanelHeight)
        val (dialogCenterX, dialogCenterY) = dialogCenter()
        val panelX = dialogCenterX - panelWidth / 2f
        val panelY = dialogCenterY - panelHeight / 2f
        val compactDialog = panelHeight < desiredPanelHeight || panelWidth < 240f * uiScale
        shapes.projectionMatrix = uiCamera.combined
        enableShapeBlending()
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
            if (phase == GamePhase.PAUSED) ">  RESUME" else "REPLAY",
            primaryButtonBounds(),
            cyan,
        )
        if (phase == GamePhase.PAUSED) {
            drawButtonLabel("RESTART", secondaryButtonBounds(), amber)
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
        resetInputState()
        session.onHostBackgrounded()
    }

    override fun resume() {
        DiagnosticLog.info("Screen.resume called")
        resetInputState()
        session.onHostForegrounded()
    }

    override fun hide() {
        DiagnosticLog.info("Screen.hide called")
        screenVisible = false
        screenGeneration += 1L
        resetInputState()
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
        resetInputState()
        scope?.cancel()
        scope = null
        if (Gdx.input.inputProcessor === inputProcessor) {
            Gdx.input.inputProcessor = null
        }
        inputProcessor = null
        if (::shapes.isInitialized) shapes.dispose()
        if (::batch.isInitialized) batch.dispose()
        if (::font.isInitialized) font.dispose()
        if (::energyTexture.isInitialized) energyTexture.dispose()
        energyShader?.dispose()
        energyShader = null
    }
}
