package com.openmemo.glasses.ui

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import androidx.test.core.app.ApplicationProvider
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.data.CommandMatcher
import com.openmemo.glasses.data.SettingsStore
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.util.ReflectionHelpers
import java.io.File

// The JVM has no Android Keystore, so the encrypted preferences become plain ones in tests.
@Implements(EncryptedSharedPreferences::class)
class ShadowEncryptedPreferences {
    companion object {
        @JvmStatic
        @Implementation
        fun create(
            context: Context,
            fileName: String,
            masterKey: MasterKey,
            keyScheme: EncryptedSharedPreferences.PrefKeyEncryptionScheme,
            valueScheme: EncryptedSharedPreferences.PrefValueEncryptionScheme
        ): SharedPreferences = context.getSharedPreferences(fileName, Context.MODE_PRIVATE)
    }
}

@Implements(MasterKey.Builder::class)
class ShadowMasterKeyBuilder {
    @Implementation
    fun build(): MasterKey = ReflectionHelpers.callConstructor(
        MasterKey::class.java,
        ReflectionHelpers.ClassParameter.from(String::class.java, "test"),
        ReflectionHelpers.ClassParameter.from(Any::class.java, null)
    )
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    qualifiers = "w411dp-h891dp-xhdpi",
    shadows = [ShadowEncryptedPreferences::class, ShadowMasterKeyBuilder::class],
    instrumentedPackages = ["androidx.security.crypto"]
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiSmokeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<OpenMemoApp>()

    private fun launch() = compose.setContent { OpenMemoTheme { OpenMemoRoot(app) } }

    private fun tapTab(label: String) = compose.onNodeWithContentDescription(label).performClick()

    private fun back() {
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    }

    private fun shows(text: String) =
        check(compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()) { "not on screen: $text" }

    private fun snapshot(name: String) {
        if (compose.mainClock.autoAdvance) compose.waitForIdle()
        val dir = File("build/ui-screens").apply { mkdirs() }
        lateinit var bitmap: Bitmap
        compose.activityRule.scenario.onActivity { activity ->
            val view = activity.window.decorView
            bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
        }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // Their screens animate forever (pulse rings), so the clock is stepped by hand.
    private fun settle() = compose.mainClock.advanceTimeBy(1_500)

    private fun open(label: String) {
        tapTab(label)
        settle()
    }

    @Test
    fun everyTabOpens() {
        compose.mainClock.autoAdvance = false
        launch()
        settle()
        snapshot("home")
        listOf("My day", "AI", "Record", "Prompter", "Home").forEach { label ->
            open(label)
            snapshot("tab-" + label.lowercase().replace(' ', '-'))
        }
    }

    @Test
    fun everySettingsPageOpens() {
        launch()
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.waitForIdle()
        listOf("Glasses", "About me", "Storage", "AI service", "Recordings", "Notifications", "App layout", "Advanced").forEach { row ->
            compose.onNodeWithText(row).performScrollTo().performClick()
            compose.waitForIdle()
            // The page replaced the list (the list's other rows are gone).
            check(compose.onAllNodesWithText("Which apps reach the glasses").fetchSemanticsNodes().isEmpty()) { "$row did not open" }
            compose.onNodeWithContentDescription("Back").assertExists()
            snapshot("settings-" + row.lowercase().replace(' ', '-'))
            back()
            compose.waitForIdle()
            shows("Which apps reach the glasses")
        }
    }

    @Test
    fun aMeetingStartedOnThePhoneGetsTheTypedTitle() {
        compose.mainClock.autoAdvance = false
        launch()
        settle()
        open("Record")
        compose.onNodeWithText("Title (optional)").performTextInput("Budget review")
        compose.onNodeWithText("Start from phone").performClick()
        settle()
        assertEquals("Budget review", app.recordings.active.value?.title)
        app.recordings.stopMeeting()
    }

    @Test
    fun commandModelIsOnByDefault_andHomeSaysWhenItCannotRun() {
        // An older install stored "exact phrases" without the user ever choosing it.
        app.getSharedPreferences("openmemo_settings_v1", Context.MODE_PRIVATE).edit().putString("cmd_matcher", "KEYWORDS").commit()
        assertEquals(CommandMatcher.GEMMA, SettingsStore(app).settings.value.commandMatcher)
        compose.mainClock.autoAdvance = false
        launch()
        settle()
        shows("Command model is off")
        snapshot("home-model-off")
    }
}
