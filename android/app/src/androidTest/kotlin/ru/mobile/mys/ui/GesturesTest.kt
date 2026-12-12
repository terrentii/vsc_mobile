package ru.mobile.mys.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test

class GesturesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun swipedMessageReplies_andReturns() {
        var replies by mutableStateOf(0)
        compose.setContent {
            MysTheme(true) {
                SwipeToReply(true, { replies++ }) { Box(Modifier.fillMaxWidth().height(if (replies > 0) 90.dp else 60.dp).testTag("m")) }
            }
        }
        repeat(3) { i ->
            compose.onNodeWithTag("m").performTouchInput { swipeLeft(right * 0.9f, right * 0.2f, 120) }
            compose.waitForIdle()
            assertEquals(i + 1, replies)
            assertEquals(0.dp, compose.onNodeWithTag("m").getUnclippedBoundsInRoot().left)
        }
    }

    @Test fun tapOutsideFieldClosesKeyboard() {
        compose.setContent {
            MysTheme(true) {
                Column(Modifier.fillMaxSize().closesKeyboard()) {
                    BrutalField("", {}, "", tag = "field")
                    Box(Modifier.keepsKeyboard().size(60.dp).testTag("send").clickable {})
                    Box(Modifier.size(200.dp).testTag("photo").clickable {})
                }
            }
        }
        compose.onNodeWithTag("field").performClick().assertIsFocused()
        compose.onNodeWithTag("send").performClick()
        compose.onNodeWithTag("photo").performTouchInput { swipeUp() }
        compose.onNodeWithTag("field").assertIsFocused()
        compose.onNodeWithTag("photo").performClick()
        compose.onNodeWithTag("field").assertIsNotFocused()
    }

    /** Снимок, повёрнутый отметкой камеры, показываем так, как его держали. */
    @Test fun photoIsShownUpright() {
        val f = File(compose.activity.cacheDir, "side.jpg")
        for ((tag, red) in listOf(6 to (90 to 10), 8 to (10 to 190), 3 to (190 to 90), 1 to (10 to 10))) {
            // красный левый верхний угол лежащего кадра 200×100
            val b = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
            for (x in 0 until 200) for (y in 0 until 100) b.setPixel(x, y, if (x < 40 && y < 40) Color.RED else Color.BLUE)
            f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 100, it) }
            ExifInterface(f.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, "$tag"); saveAttributes() }
            val out = decode(f.readBytes(), 1024)!!.asAndroidBitmap()
            assertEquals(if (tag == 6 || tag == 8) 100 to 200 else 200 to 100, out.width to out.height, "отметка $tag")
            assertTrue(Color.red(out.getPixel(red.first, red.second)) > 200, "угол не там, отметка $tag")
        }
    }
}
