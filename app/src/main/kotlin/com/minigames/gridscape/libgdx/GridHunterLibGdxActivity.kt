package com.minigames.gridscape.libgdx

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.badlogic.gdx.backends.android.AndroidApplication
import com.badlogic.gdx.backends.android.AndroidApplicationConfiguration
import com.minigames.core.models.Difficulty
import com.minigames.core.storage.RadialControllerSide
import com.minigames.core.storage.RadialControllerSize
import com.minigames.gridscape.diagnostics.DiagnosticLog

class GridHunterLibGdxActivity : AndroidApplication() {

    private var libGdxInitialized = false
    private var initializationFailed = false

    companion object {
        const val EXTRA_RADIAL_SIDE = "gridhunter.extra.RADIAL_SIDE"
        const val EXTRA_RADIAL_SIZE = "gridhunter.extra.RADIAL_SIZE"
        const val EXTRA_RADIAL_OPACITY = "gridhunter.extra.RADIAL_OPACITY"

        fun createIntent(
            context: Context,
            difficulty: Difficulty,
            side: RadialControllerSide,
            size: RadialControllerSize,
            opacity: Float,
        ): Intent = Intent(context, GridHunterLibGdxActivity::class.java)
            .putExtra(GridHunterLibGdxContract.EXTRA_DIFFICULTY, difficulty.name)
            .putExtra(EXTRA_RADIAL_SIDE, side.name)
            .putExtra(EXTRA_RADIAL_SIZE, size.name)
            .putExtra(EXTRA_RADIAL_OPACITY, opacity.coerceIn(0.25f, 1f))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        DiagnosticLog.install(applicationContext)
        DiagnosticLog.info("LibGDX Activity onCreate: entering; savedState=${savedInstanceState != null}")
        super.onCreate(savedInstanceState)
        DiagnosticLog.info("LibGDX Activity onCreate: AndroidApplication super.onCreate completed")

        val config = AndroidApplicationConfiguration().apply {
            useImmersiveMode = true
            useWakelock = true
        }
        val rawDifficulty = intent.getStringExtra(GridHunterLibGdxContract.EXTRA_DIFFICULTY)
        val difficulty = rawDifficulty
            ?.let { requested -> Difficulty.entries.firstOrNull { it.name == requested } }
            ?: Difficulty.EASY
        val radialSide = intent.getStringExtra(EXTRA_RADIAL_SIDE)
            ?.let { raw -> runCatching { RadialControllerSide.valueOf(raw) }.getOrNull() }
            ?: RadialControllerSide.RIGHT
        val radialSize = intent.getStringExtra(EXTRA_RADIAL_SIZE)
            ?.let { raw -> runCatching { RadialControllerSize.valueOf(raw) }.getOrNull() }
            ?: RadialControllerSize.MEDIUM
        val radialOpacity = intent.getFloatExtra(EXTRA_RADIAL_OPACITY, 0.75f).coerceIn(0.25f, 1f)
        DiagnosticLog.info("LibGDX Activity: difficulty=$difficulty; radial=$radialSide/$radialSize/$radialOpacity")

        try {
            DiagnosticLog.info("LibGDX Activity: calling initialize()")
            initialize(GridHunterLibGdxGame(difficulty, radialSide, radialSize, radialOpacity) { finish() }, config)
            libGdxInitialized = true
            DiagnosticLog.info("LibGDX Activity: initialize() returned")
        } catch (failure: Throwable) {
            initializationFailed = true
            DiagnosticLog.error("LibGDX Activity: initialize() threw", failure)
            AlertDialog.Builder(this)
                .setTitle("GridHunter indítási hiba")
                .setMessage("${failure::class.java.name}: ${failure.message}\n\nA részletes napló a főmenü Diagnosztika pontjában található.")
                .setPositiveButton("OK") { _, _ -> finish() }
                .setCancelable(false)
                .show()
        }
    }

    override fun onResume() {
        DiagnosticLog.info("LibGDX Activity onResume")
        try {
            // Android requires every Activity override to call through to super.
            // AndroidApplication may still fail here if initialize() did not complete.
            super.onResume()
        } catch (failure: Throwable) {
            DiagnosticLog.error("LibGDX Activity super.onResume failed", failure)
            if (initializationFailed) finish() else throw failure
        }
    }

    override fun onPause() {
        DiagnosticLog.info("LibGDX Activity onPause")
        try {
            super.onPause()
        } catch (failure: Throwable) {
            DiagnosticLog.error("LibGDX Activity super.onPause failed", failure)
            if (!initializationFailed) throw failure
        }
    }

    override fun onDestroy() {
        DiagnosticLog.info("LibGDX Activity onDestroy")
        super.onDestroy()
    }
}
