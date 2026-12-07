package com.minigames.gridscape.libgdx

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.badlogic.gdx.backends.android.AndroidApplication
import com.badlogic.gdx.backends.android.AndroidApplicationConfiguration
import com.minigames.core.input.ControlMode
import com.minigames.core.models.Difficulty
import com.minigames.gridscape.diagnostics.DiagnosticLog

class GridHunterLibGdxActivity : AndroidApplication() {

    private var libGdxInitialized = false
    private var initializationFailed = false

    companion object {
        const val EXTRA_CONTROL_MODE = "gridhunter.extra.CONTROL_MODE"

        fun createIntent(
            context: Context,
            difficulty: Difficulty,
            controlMode: ControlMode,
        ): Intent = Intent(context, GridHunterLibGdxActivity::class.java)
            .putExtra(GridHunterLibGdxContract.EXTRA_DIFFICULTY, difficulty.name)
            .putExtra(EXTRA_CONTROL_MODE, controlMode.name)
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
        val controlMode = intent.getStringExtra(EXTRA_CONTROL_MODE)
            ?.let { raw -> runCatching { ControlMode.valueOf(raw) }.getOrNull() }
            ?: ControlMode.HYBRID
        DiagnosticLog.info("LibGDX Activity: difficulty=$difficulty; controlMode=$controlMode")

        try {
            DiagnosticLog.info("LibGDX Activity: calling initialize()")
            initialize(GridHunterLibGdxGame(difficulty, controlMode) { finish() }, config)
            libGdxInitialized = true
            DiagnosticLog.info("LibGDX Activity: initialize() returned")
        } catch (failure: Throwable) {
            initializationFailed = true
            DiagnosticLog.error("LibGDX Activity: initialize() threw", failure)
            AlertDialog.Builder(this)
                .setTitle("GridHunter indítási hiba")
                .setMessage("${failure::class.java.name}: ${failure.message}\n\nA részletes hibanapló a készülék belső alkalmazástárhelyén kerül rögzítésre.")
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
