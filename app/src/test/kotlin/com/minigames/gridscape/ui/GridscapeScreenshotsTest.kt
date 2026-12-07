package com.minigames.gridscape.ui

import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.minigames.gridscape.MainActivity
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class GridscapeScreenshotsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun difficultySelectionScreen() {
        composeRule.onNodeWithText("INDÍTÁS").performClick()
        composeRule.onNodeWithText("CHOOSE DIFFICULTY").assertExists()

        composeRule.onRoot().captureRoboImage()
    }

    @Test
    fun settingsScreen() {
        composeRule.onNodeWithText("BEÁLLÍTÁSOK").performClick()
        composeRule.onNodeWithText("SETTINGS").assertExists()

        composeRule.onRoot().captureRoboImage()
    }

    @Test
    fun easyGameScreen() {
        composeRule.onNodeWithText("INDÍTÁS").performClick()
        composeRule.onNodeWithText("CHOOSE DIFFICULTY").assertExists()
        composeRule.onNodeWithText("EASY").performClick()
        composeRule.onNodeWithText("GRID HUNTER · EASY").assertExists()
        composeRule.onNodeWithText("START").assertExists()

        composeRule.onRoot().captureRoboImage()
    }

    @Test
    fun diagnosticsScreen() {
        composeRule.onNodeWithText("DIAGNOSTIKA / HIBANAPLÓ").performClick()
        composeRule.onNodeWithText("DIAGNOSZTIKA").assertExists()

        composeRule.onRoot().captureRoboImage()
    }
}
