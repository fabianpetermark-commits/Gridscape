package com.minigames.gridscape.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.minigames.core.input.ControlMode
import com.minigames.core.models.Difficulty
import com.minigames.core.models.GameDescriptor
import com.minigames.core.models.GameId
import com.minigames.core.models.GameStats
import com.minigames.core.rendering.LocalMiniGamesColors
import com.minigames.core.storage.MiniGamesStorage
import com.minigames.core.storage.UserSettings
import com.minigames.games.gridhunter.logic.GridHunterConfig
import com.minigames.games.gridhunter.logic.GridHunterMeta
import com.minigames.gridscape.libgdx.GridHunterLibGdxActivity
import com.minigames.gridscape.diagnostics.DiagnosticLog
import com.minigames.games.gridhunter.ui.GridHunterScreen
import java.util.Locale
import kotlinx.coroutines.launch

private sealed interface AppRoute {
    data object MainMenu : AppRoute
    data object Settings : AppRoute
    data object Diagnostics : AppRoute
    data object DifficultySelect : AppRoute
    data class Playing(val difficulty: Difficulty, val progressiveMode: Boolean = false) : AppRoute
}

@Composable
fun GridscapeApp(
    storage: MiniGamesStorage,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val settings by storage.settingsRepository.settings.collectAsStateWithLifecycle(
        initialValue = UserSettings(),
    )
    val gridHunterStats by storage.statsRepository
        .observeAllStatsForGame(GridHunterMeta.ID)
        .collectAsStateWithLifecycle(initialValue = emptyMap())

    var route by remember { mutableStateOf<AppRoute>(AppRoute.MainMenu) }

    BackHandler(enabled = route != AppRoute.MainMenu) {
        route = when (route) {
            AppRoute.MainMenu -> AppRoute.MainMenu
            AppRoute.Settings, AppRoute.Diagnostics, AppRoute.DifficultySelect -> AppRoute.MainMenu
            is AppRoute.Playing -> AppRoute.DifficultySelect
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(LocalMiniGamesColors.current.background)
            .safeDrawingPadding(),
    ) {
        when (val current = route) {
            AppRoute.MainMenu -> {
                MainMenuScreen(
                    onStart = { route = AppRoute.DifficultySelect },
                    onOpenSettings = { route = AppRoute.Settings },
                    onOpenDiagnostics = { route = AppRoute.Diagnostics },
                    onExit = { context.findActivity()?.finish() },
                )
            }

            AppRoute.Settings -> {
                SettingsScreen(
                    settings = settings,
                    onControlModeSelected = { mode ->
                        scope.launch { storage.settingsRepository.setControlMode(mode) }
                    },
                    onHapticsChanged = { enabled ->
                        scope.launch { storage.settingsRepository.setHapticsEnabled(enabled) }
                    },
                    onShowHintsChanged = { enabled ->
                        scope.launch { storage.settingsRepository.setShowControlHints(enabled) }
                    },
                    onBack = { route = AppRoute.MainMenu },
                )
            }

            AppRoute.Diagnostics -> {
                DiagnosticsScreen(settings = settings, onBack = { route = AppRoute.MainMenu })
            }

            AppRoute.DifficultySelect -> {
                DifficultySelectScreen(
                    game = GridHunterMeta.DESCRIPTOR,
                    statsByDifficulty = gridHunterStats,
                    onStartDifficulty = { difficulty ->
                        route = AppRoute.Playing(difficulty)
                    },
                    onStartProgressive = {
                        route = AppRoute.Playing(Difficulty.EASY, progressiveMode = true)
                    },
                    onResetStats = {
                        scope.launch { storage.statsRepository.clearStats(GridHunterMeta.ID) }
                    },
                    onBack = { route = AppRoute.MainMenu },
                )
            }

            is AppRoute.Playing -> {
                GridHunterScreen(
                    difficulty = current.difficulty,
                    progressiveMode = current.progressiveMode,
                    controlMode = settings.controlMode,
                    hapticsEnabled = settings.hapticsEnabled,
                    onGameOver = { elapsedMs, _, _ ->
                        if (!current.progressiveMode) {
                            scope.launch {
                                storage.statsRepository.recordGameResult(
                                    gameId = GridHunterMeta.ID,
                                    difficulty = current.difficulty,
                                    won = false,
                                    completionTimeMs = elapsedMs,
                                )
                            }
                        }
                    },
                    onNavigateBack = {
                        route = AppRoute.DifficultySelect
                    },
                )
            }
        }
    }
}

@Composable
private fun MainMenuScreen(
    onStart: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onExit: () -> Unit,
) {
    val colors = LocalMiniGamesColors.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "GRIDSCAPE",
            color = colors.playerCyan,
            fontSize = 34.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 4.sp,
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "ONE GRID. ONE CHALLENGE.",
            color = colors.textSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.8.sp,
        )
        Spacer(modifier = Modifier.height(52.dp))

        Button(
            onClick = onStart,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.playerCyan,
                contentColor = colors.background,
            ),
            contentPadding = PaddingValues(vertical = 16.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text("INDÍTÁS", fontWeight = FontWeight.ExtraBold, letterSpacing = 1.2.sp)
        }

        Spacer(modifier = Modifier.height(14.dp))

        OutlinedButton(
            onClick = onOpenSettings,
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(1.dp, colors.boardOuterBorder),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.textPrimary),
            contentPadding = PaddingValues(vertical = 15.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Settings,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text("BEÁLLÍTÁSOK", fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        }

        Spacer(modifier = Modifier.height(14.dp))

        TextButton(onClick = onOpenDiagnostics) {
            Text("DIAGNOSTIKA / HIBANAPLÓ", color = colors.playerCyan, fontWeight = FontWeight.SemiBold)
        }

        TextButton(onClick = onExit) {
            Text(
                text = "KILÉPÉS",
                color = colors.textSecondary,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.2.sp,
            )
        }
    }
}


@Composable
private fun DiagnosticsScreen(settings: UserSettings, onBack: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val colors = LocalMiniGamesColors.current
    var logText by remember { mutableStateOf(DiagnosticLog.read(context)) }

    LaunchedEffect(Unit) {
        logText = DiagnosticLog.read(context)
        DiagnosticLog.info("Diagnostics screen opened")
        logText = DiagnosticLog.read(context)
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Vissza", tint = colors.textPrimary)
            }
            Text("DIAGNOSZTIKA", color = colors.playerCyan, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            "A napló az alkalmazásban marad.",
            color = colors.textSecondary,
            fontSize = 12.sp,
        )
        Text(
            "Kísérleti libGDX teszt (nem a végleges játék)",
            color = colors.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Difficulty.entries.forEach { difficulty ->
                OutlinedButton(
                    onClick = {
                        DiagnosticLog.info("LIBGDX TEST tapped; difficulty=$difficulty")
                        context.startActivity(
                            GridHunterLibGdxActivity.createIntent(
                                context = context,
                                difficulty = difficulty,
                                controlMode = settings.controlMode,
                            ),
                        )
                    },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                ) {
                    Text(difficulty.name, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                logText = DiagnosticLog.read(context)
                clipboard.setText(AnnotatedString(logText))
            }) { Text("NAPLÓ MÁSOLÁSA") }
            OutlinedButton(onClick = {
                DiagnosticLog.clear(context)
                DiagnosticLog.info("Log cleared; ready for next reproduction")
                logText = DiagnosticLog.read(context)
            }) { Text("TÖRLÉS") }
        }
        Text("Naplófájl: belső alkalmazástárhely · ${logText.length} karakter", color = colors.textSecondary, fontSize = 10.sp)
        Surface(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            color = colors.surface,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, colors.boardOuterBorder),
        ) {
            SelectionContainer {
                Text(
                    text = logText,
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
                    color = colors.textPrimary,
                    fontSize = 10.sp,
                    lineHeight = 13.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
        OutlinedButton(onClick = {
            logText = DiagnosticLog.read(context)
        }, modifier = Modifier.fillMaxWidth()) { Text("FRISSÍTÉS") }
    }
}

private val difficultyScreenBackground = Color(0xFF080B14)
private val difficultyTextSecondary = Color(0xFF9AA7B8)
private val difficultySubtitle = Color(0xFFB4BFCC)
private val progressiveBackground = Color(0xFF082A35)
private val progressiveAccent = Color(0xFF22E5F0)

private const val PROGRESSIVE_EASY_LEVELS = 10
private const val PROGRESSIVE_MEDIUM_LEVELS = 5
private const val PROGRESSIVE_HARD_LEVELS = 20

private data class DifficultyCardPalette(
    val background: Color,
    val border: Color,
    val accent: Color,
)

private fun difficultyCardPalette(difficulty: Difficulty): DifficultyCardPalette =
    when (difficulty) {
        Difficulty.EASY -> DifficultyCardPalette(
            background = Color(0xFF0B3A22),
            border = Color(0xFF22C55E),
            accent = Color(0xFF34E07A),
        )
        Difficulty.MEDIUM -> DifficultyCardPalette(
            background = Color(0xFF073A47),
            border = Color(0xFF22D3EE),
            accent = Color(0xFF22E5F0),
        )
        Difficulty.HARD -> DifficultyCardPalette(
            background = Color(0xFF3A2F0E),
            border = Color(0xFFF5B800),
            accent = Color(0xFFFFC619),
        )
        Difficulty.INSANE -> DifficultyCardPalette(
            background = Color(0xFF3A1020),
            border = Color(0xFFFF2D6B),
            accent = Color(0xFFFF4D82),
        )
    }

private fun difficultyHunterCount(difficulty: Difficulty): Int =
    // Keep in sync with GridHunterLevelGenerator.buildEnemyRoles.
    when (difficulty) {
        Difficulty.EASY, Difficulty.MEDIUM -> 1
        Difficulty.HARD, Difficulty.INSANE -> 2
    }

private fun difficultySpeedSegments(difficulty: Difficulty): Int {
    val cfg = GridHunterConfig.forDifficulty(difficulty)
    val interval = minOf(cfg.pursuerIntervalMs, cfg.interceptorIntervalMs)
    return when {
        interval >= 700L -> 2
        interval >= 500L -> 3
        else -> 4
    }
}

private fun gridHunterDifficultySubtitle(difficulty: Difficulty): String = when (difficulty) {
    Difficulty.EASY -> "Open 8×8 grid"
    Difficulty.MEDIUM -> "Cuts off your escape path"
    Difficulty.HARD -> "Coordinated pursuit and flank"
    Difficulty.INSANE -> "Dynamic hunters, 5–10 obstacles"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DifficultySelectScreen(
    game: GameDescriptor,
    statsByDifficulty: Map<Difficulty, GameStats>,
    onStartDifficulty: (Difficulty) -> Unit,
    onStartProgressive: () -> Unit,
    onResetStats: () -> Unit,
    onBack: () -> Unit,
) {
    var showConfirmReset by remember { mutableStateOf(false) }

    if (showConfirmReset) {
        AlertDialog(
            onDismissRequest = { showConfirmReset = false },
            containerColor = Color(0xFF0E1522),
            title = { Text("Reset Statistics?", color = Color.White) },
            text = {
                Text(
                    "Clear all records for ${game.title}?",
                    color = difficultySubtitle,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showConfirmReset = false
                        onResetStats()
                    },
                ) {
                    Text("RESET", color = Color(0xFFFF4D82), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmReset = false }) {
                    Text("CANCEL", color = difficultyTextSecondary)
                }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(difficultyScreenBackground)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    modifier = Modifier.size(20.dp),
                    tint = difficultyTextSecondary,
                )
            }

            Text(
                text = "CHOOSE DIFFICULTY",
                color = progressiveAccent,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.8.sp,
            )

            IconButton(onClick = { showConfirmReset = true }) {
                Icon(
                    imageVector = Icons.Filled.DeleteOutline,
                    contentDescription = "Reset Stats",
                    modifier = Modifier.size(20.dp),
                    tint = difficultyTextSecondary,
                )
            }
        }

        Spacer(modifier = Modifier.height(3.dp))

        Surface(
            modifier = Modifier.fillMaxWidth().clickable(onClick = onStartProgressive),
            color = progressiveBackground,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.5.dp, progressiveAccent),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            ) {
                Text(
                    text = "PROGRESSZÍV",
                    color = progressiveAccent,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.2.sp,
                )

                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ProgressiveLevelChip("$PROGRESSIVE_EASY_LEVELS EASY")
                    ProgressiveLevelSeparator()
                    ProgressiveLevelChip("$PROGRESSIVE_MEDIUM_LEVELS MEDIUM")
                    ProgressiveLevelSeparator()
                    ProgressiveLevelChip("$PROGRESSIVE_HARD_LEVELS HARD")
                    ProgressiveLevelSeparator()
                    ProgressiveLevelChip("∞ INSANE")
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(progressiveAccent, RoundedCornerShape(10.dp))
                        .padding(8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "START CHALLENGE",
                        color = Color(0xFF06242B),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 1.44.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        game.supportedDifficulties.forEach { difficulty ->
            val stats = statsByDifficulty[difficulty] ?: GameStats()
            val palette = difficultyCardPalette(difficulty)

            Surface(
                modifier = Modifier.fillMaxWidth().clickable { onStartDifficulty(difficulty) },
                color = palette.background,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.5.dp, palette.border),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = difficulty.name,
                            color = palette.accent,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 1.2.sp,
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "HUNTERS",
                                color = difficultyTextSecondary,
                                fontSize = 11.sp,
                            )
                            repeat(difficultyHunterCount(difficulty)) {
                                Box(
                                    modifier = Modifier
                                        .size(9.dp)
                                        .background(palette.accent, CircleShape),
                                )
                            }
                        }
                    }

                    Text(
                        text = gridHunterDifficultySubtitle(difficulty),
                        color = difficultySubtitle,
                        fontSize = 12.sp,
                        maxLines = 1,
                        modifier = Modifier.fillMaxWidth().padding(top = 3.dp, bottom = 8.dp),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            val filledSegments = difficultySpeedSegments(difficulty)
                            repeat(4) { index ->
                                Box(
                                    modifier = Modifier
                                        .size(width = 16.dp, height = 5.dp)
                                        .background(
                                            color = palette.accent.copy(
                                                alpha = if (index < filledSegments) 1f else 0.3f,
                                            ),
                                            shape = RoundedCornerShape(2.dp),
                                        ),
                                )
                            }
                        }

                        Text(
                            text = "PLAYED ${stats.gamesPlayed} · BEST ${stats.bestCompletionTimeMs?.let { String.format(Locale.US, "%.2fs", it / 1000.0) } ?: "--"}",
                            color = difficultyTextSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgressiveLevelChip(label: String) {
    Surface(
        color = Color(0xFF0E4250),
        shape = RoundedCornerShape(percent = 50),
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            color = Color(0xFF7FF0F8),
            fontSize = 11.sp,
            letterSpacing = 0.44.sp,
        )
    }
}

@Composable
private fun ProgressiveLevelSeparator() {
    Text(
        text = "›",
        color = Color(0xFF4A7A85),
        fontSize = 11.sp,
    )
}

@Composable
private fun SettingsScreen(
    settings: UserSettings,
    onControlModeSelected: (ControlMode) -> Unit,
    onHapticsChanged: (Boolean) -> Unit,
    onShowHintsChanged: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalMiniGamesColors.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = colors.textPrimary,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "SETTINGS",
                color = colors.playerCyan,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.6.sp,
            )
        }

        Surface(
            color = colors.surface,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, colors.boardOuterBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "INPUT MODE",
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ControlMode.entries.forEach { mode ->
                        val selected = settings.controlMode == mode
                        FilterChip(
                            selected = selected,
                            onClick = { onControlModeSelected(mode) },
                            label = {
                                Text(
                                    text = mode.name,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.playerCyan,
                                selectedLabelColor = colors.background,
                                containerColor = colors.surfaceElevated,
                                labelColor = colors.textSecondary,
                            ),
                        )
                    }
                }
            }
        }

        Surface(
            color = colors.surface,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, colors.boardOuterBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                SettingsToggleRow(
                    title = "Haptic Feedback",
                    subtitle = "Vibrate on directional steps and game over",
                    checked = settings.hapticsEnabled,
                    onCheckedChange = onHapticsChanged,
                )

                SettingsToggleRow(
                    title = "Control Hints",
                    subtitle = "Display input tips before starting a round",
                    checked = settings.showControlHints,
                    onCheckedChange = onShowHintsChanged,
                )
            }
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = LocalMiniGamesColors.current

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = colors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(text = subtitle, color = colors.textSecondary, fontSize = 12.sp)
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.background,
                checkedTrackColor = colors.playerCyan,
            ),
        )
    }
}

@Composable
private fun difficultyAccentColor(difficulty: Difficulty): Color {
    val colors = LocalMiniGamesColors.current
    return when (difficulty) {
        Difficulty.EASY -> colors.exitGreen
        Difficulty.MEDIUM -> colors.playerCyan
        Difficulty.HARD -> colors.accentAmber
        Difficulty.INSANE -> colors.enemyRed
    }
}

private fun gridHunterDifficultySummary(difficulty: Difficulty): String = when (difficulty) {
    Difficulty.EASY -> "1 Pursuer (750ms) \u00b7 Open 8\u00d78 grid"
    Difficulty.MEDIUM -> "1 Fast Interceptor (350ms) \u00b7 Cuts off escape path"
    Difficulty.HARD -> "2 Hunters (500ms) \u00b7 Coordinated pursuit & flank"
    Difficulty.INSANE -> "2 Dynamic Hunters (450\u2013500ms) \u00b7 5\u201310 Obstacles"
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
