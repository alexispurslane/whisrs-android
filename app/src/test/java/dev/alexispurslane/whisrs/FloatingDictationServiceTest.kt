package dev.alexispurslane.whisrs

import android.Manifest
import android.app.Notification
import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import dev.alexispurslane.whisrs.core.DictationCoordinator
import dev.alexispurslane.whisrs.core.DictationSurface
import dev.alexispurslane.whisrs.core.DockedEdge
import dev.alexispurslane.whisrs.core.ServerSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowWindowManagerImpl
import org.robolectric.util.ReflectionHelpers
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration

/**
 * Drives the real service the way a person does, with fingers on the overlay, and checks what they
 * would notice: where the overlay is, and whether the microphone is on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h800dp-notnight-xhdpi")
class FloatingDictationServiceTest {
    private lateinit var controller: ServiceController<FloatingDictationService>
    private lateinit var service: FloatingDictationService
    private lateinit var settings: SettingsStore

    /** Accepts connections and never answers, so that recordings stay open without a network. */
    private val silentServer = ServerSocket(0, 50, InetAddress.getLoopbackAddress())

    @Before
    fun showTheBubble() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(FRAME)
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowAudioRecord.setSourceProvider { QuietRoom }
        settings = SettingsStore(app)
        settings.save(ServerSettings(url = "ws://127.0.0.1:${silentServer.localPort}/realtime", model = "test"))
        settings.saveBubblePlacement(DockedEdge.RIGHT, isLandscape = false, yFraction = 0.5f)

        controller = Robolectric.buildService(FloatingDictationService::class.java).create()
        service = controller.get()
        ReflectionHelpers.callInstanceMethod<Unit>(service, "onServiceConnected")
        showKeyboard(top = KEYBOARD_TOP)
        focusATextField()
        letPass(1_000)
        assertTrue("the bubble has to show up first", isIdleBubble())
    }

    @After
    fun tearDown() {
        controller.destroy()
        // Lets every pending frame run out, because Compose keeps using the same frame clock.
        letPass(500)
        silentServer.close()
        DictationCoordinator.clearBubbleSnooze()
    }

    // --- Ordinary touches ---

    @Test
    fun aTapRecordsEvenIfTheFingerWobbles() {
        val home = overlayLeft()
        press(bubbleCenter())
        moveBy(-6f, 5f)
        assertEquals("follows from the first pixel", home - 6f, overlayLeft(), 1f)
        lift()
        letPass(600)
        assertTrue(isRecording())
        assertEquals("and settles back", 0, overlayParams().x)
    }

    @Test
    fun holdingTalksUntilLetGo() {
        press(bubbleCenter())
        letPass(300)
        assertFalse("not yet", isRecording())
        letPass(120)
        assertTrue(isRecording())
        lift()
        letPass(6_000)
        assertFalse(isRecording())
        assertTrue(isIdleBubble())
    }

    @Test
    fun aDragMovesTheBubbleWithTheFingerAndMakesThatSideHome() {
        val start = overlayLeft()
        press(bubbleCenter())
        for (step in 1..30) {
            moveBy(-15f, 4f)
            assertEquals("step $step", start - 15f * step, overlayLeft(), 1f)
        }
        letPass(200)
        moveBy(0f, 0f)
        lift()
        letPass(1_500)
        assertEquals(0f, overlayLeft(), 0f)
        assertEquals(DockedEdge.LEFT, settings.loadBubbleAppearance().dockedEdge)
        assertFalse(isRecording())
    }

    @Test
    fun aKeyPopupDoesNotMoveTheBubble() {
        moveHomeTo(yFraction = 1f)
        assertEquals("rests on the keyboard", KEYBOARD_TOP.toFloat(), overlayTop() + overlay().height, 1f)

        val before = overlayTop()
        showKeyboard(top = 0)
        letPass(1_000)
        assertEquals("FUTO takes touches everywhere while a popup is open", before, overlayTop(), 0f)
        showKeyboard(top = KEYBOARD_TOP)
        letPass(1_000)
        assertEquals(before, overlayTop(), 0f)
    }

    // --- While the pill shrinks into the bubble ---

    @Test
    fun touchingTheVanishingPillNeverRecords() {
        val places = mapOf<String, () -> Float>(
            "on the pill" to { overlayLeft() + overlay().width * 0.2f },
            "on its middle" to { overlayLeft() + overlay().width * 0.5f },
            "just beside the bubble" to { bubbleLeft() + dp(6) },
        )
        for (delay in listOf(16L, 64L, 112L)) {
            for ((place, x) in places) {
                for (holdMs in listOf(0L, 700L)) {
                    val seen = "$delay ms into the collapse, $place, held for $holdMs ms"
                    recordThenCancel()
                    letPass(delay)
                    assertFalse("$seen: has to be collapsing still", isIdleBubble())
                    press(x(), rowCenterY())
                    // Away from the edge, or an overlay stuck to the finger would not show.
                    moveBy(-2f, 1f)
                    moveBy(-2f, 0f)
                    letPass(holdMs)
                    lift()
                    letPass(1_200)
                    assertFalse(seen, isRecording())
                    assertTrue(seen, isIdleBubble())
                    assertEquals("$seen: has to be home", 0, overlayParams().x)
                }
            }
        }
    }

    @Test
    fun theNewBubbleWorksBeforeThePillIsGone() {
        recordThenCancel()
        letPass(40)
        press(bubbleCenter())
        lift()
        letPass(100)
        assertTrue(isRecording())
    }

    @Test
    fun aDroppedPillCollapsesIntoTheNearestEdge() = collapseOnTheLeft(fingerDown = false)

    @Test
    fun aDroppedPillCollapsesIntoTheNearestEdgeUnderAFinger() = collapseOnTheLeft(fingerDown = true)

    private fun collapseOnTheLeft(fingerDown: Boolean) {
        tapTheBubble()
        press(overlayLeft() + overlay().width / 2f, rowCenterY())
        repeat(20) { moveBy(-10f, -5f) }
        letPass(200)
        moveBy(0f, 0f)
        lift()
        letPass(1_500)
        val pillLeft = overlayLeft()
        assertTrue("dropped away from the edge: $pillLeft", pillLeft > 20f)

        if (fingerDown) press(overlayLeft() + overlay().width / 2f, rowCenterY())
        cancelFromNotification()
        var last = bubbleLeft()
        assertEquals("starts in the pill's left corner", pillLeft, last, 1f)
        repeat(80) {
            letPass(FRAME.toMillis())
            val now = bubbleLeft()
            assertTrue("went from $last to $now", now <= last + 1f && last - now < 40f)
            last = now
        }
        if (fingerDown) {
            lift()
            letPass(1_500)
        }
        assertTrue(isIdleBubble())
        assertEquals(0f, overlayLeft(), 0f)
    }

    // --- Growing ---

    @Test
    fun talkingNearTheTopKeepsEverythingOnScreen() {
        moveHomeTo(yFraction = 0f)
        val bubbleHeight = overlay().height
        val top = overlayTop()

        press(bubbleCenter())
        letPass(1_000)
        assertTrue("the lock hint sits above the pill", overlay().height > bubbleHeight)
        assertTrue("moved from $top to ${overlayTop()}", overlayTop() >= top - 1f)
        lift()
    }

    // --- Configuration changes ---

    @Test
    fun darkModeDoesNotDisturbADragOrAParkedPill() {
        press(bubbleCenter())
        moveBy(-200f, -200f)
        val dragged = overlayLeft() to overlayTop()
        switchTo("night")
        assertEquals(dragged, overlayLeft() to overlayTop())
        moveBy(-1f, 0f)
        assertEquals(dragged.first - 1f, overlayLeft(), 1f)
        letPass(200)
        moveBy(0f, 0f)
        lift()
        letPass(1_500)

        tapTheBubble()
        press(overlayLeft() + overlay().width / 2f, rowCenterY())
        repeat(10) { moveBy(-10f, 0f) }
        letPass(200)
        moveBy(0f, 0f)
        lift()
        letPass(1_500)
        val parked = overlayLeft() to overlayTop()
        switchTo("notnight")
        letPass(1_000)
        assertEquals(parked, overlayLeft() to overlayTop())
    }

    @Test
    fun rotatingEndsADragAndIgnoresTheRestOfIt() {
        press(bubbleCenter())
        moveBy(-300f, -200f)
        switchTo("w800dp-h411dp-land")
        val home = overlayLeft() to overlayTop()
        assertEquals(0, overlayParams().x)

        moveBy(-100f, 50f)
        lift()
        letPass(1_500)
        assertEquals(home, overlayLeft() to overlayTop())
        assertEquals(DockedEdge.RIGHT, settings.loadBubbleAppearance().dockedEdge)
        assertFalse(isRecording())
    }

    // --- Snoozing ---

    @Test
    fun droppingOnTheSnoozeBarSnoozes() {
        letPass(1_000)
        dragTheBubbleOntoTheSnoozeBar()
        assertTrue(isSnoozeBarShowing())
        lift()
        assertTrue(DictationCoordinator.isBubbleSnoozed())
    }

    @Test
    fun darkModeDuringADragForgetsNoSnoozeSlotAndHidesNoBar() {
        letPass(1_000)
        dragTheBubbleOntoTheSnoozeBar()
        switchTo("night")
        assertTrue("the bar has to stay for this drag", isSnoozeBarShowing())

        repeat(20) { moveBy(0f, -50f) }
        letPass(300)
        moveBy(0f, 0f)
        lift()
        assertFalse("dropped far above the bar", DictationCoordinator.isBubbleSnoozed())
    }

    @Test
    fun droppingWhereNoSnoozeBarEverShowedDoesNotSnooze() {
        tapTheBubble()
        press(overlayLeft() + overlay().width / 2f, rowCenterY())
        moveBy(0f, 60f)
        cancelFromNotification()
        letPass(300)
        repeat(20) { moveBy(0f, 60f) }
        letPass(300)
        moveBy(0f, 0f)
        assertFalse(isSnoozeBarShowing())
        lift()
        assertFalse(DictationCoordinator.isBubbleSnoozed())
    }

    // --- What a person sees ---

    private fun overlay(): View = windows().single { it.second.width == WindowManager.LayoutParams.WRAP_CONTENT }.first

    private fun overlayParams() = overlay().layoutParams as WindowManager.LayoutParams

    private fun isDockedLeft() =
        overlayParams().gravity and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.LEFT

    private fun overlayLeft(): Float {
        val inset = overlayParams().x
        return (if (isDockedLeft()) inset else screenWidth() - overlay().width - inset).toFloat()
    }

    private fun overlayTop(): Float = (screenHeight() - overlayParams().y - overlay().height).toFloat()

    /** The bubble always sits in the corner that the window is anchored to. */
    private fun bubbleLeft(): Float =
        if (isDockedLeft()) overlayLeft() else overlayLeft() + overlay().width - bubbleWindowWidth()

    private fun bubbleCenter(): Pair<Float, Float> = bubbleLeft() + bubbleWindowWidth() / 2f to rowCenterY()

    private fun rowCenterY(): Float =
        overlayTop() + overlay().height - dp(OverlayMetrics.SHADOW_BOTTOM_DP + BubbleSize.Default.visualDp / 2)

    private fun bubbleWindowWidth(): Float = dp(BubbleSize.Default.visualDp + 2 * OverlayMetrics.SHADOW_HORIZONTAL_DP)

    private fun isIdleBubble(): Boolean = windows().any { it.second.width == WindowManager.LayoutParams.WRAP_CONTENT } &&
        overlay().width <= bubbleWindowWidth() + 2

    private fun isSnoozeBarShowing(): Boolean = windows().any { (view, params) ->
        params.width == WindowManager.LayoutParams.MATCH_PARENT && view.visibility == View.VISIBLE
    }

    private fun isRecording(): Boolean = DictationCoordinator.activeSurface() == DictationSurface.FloatingBubble

    private fun windows(): List<Pair<View, WindowManager.LayoutParams>> {
        val manager = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return Shadow.extract<ShadowWindowManagerImpl>(manager).views
            .map { it to it.layoutParams as WindowManager.LayoutParams }
    }

    private fun screenWidth() = service.resources.displayMetrics.widthPixels

    private fun screenHeight() = service.resources.displayMetrics.heightPixels

    private fun dp(dp: Int): Float = dp * service.resources.displayMetrics.density

    // --- What a person does ---

    private var downTime = 0L
    private var fingerX = 0f
    private var fingerY = 0f

    /** Lets time pass, a frame at a time, as it would on a device. */
    private fun letPass(ms: Long) {
        val end = SystemClock.uptimeMillis() + ms
        do {
            shadowOf(Looper.getMainLooper()).idleFor(FRAME)
        } while (SystemClock.uptimeMillis() < end)
    }

    private fun press(at: Pair<Float, Float>) = press(at.first, at.second)

    private fun press(x: Float, y: Float) {
        fingerX = x
        fingerY = y
        downTime = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN)
    }

    private fun moveBy(dx: Float, dy: Float) {
        fingerX += dx
        fingerY += dy
        send(MotionEvent.ACTION_MOVE)
    }

    private fun lift() = send(MotionEvent.ACTION_UP)

    private fun send(action: Int) {
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, fingerX, fingerY, 0)
        event.offsetLocation(-overlayLeft(), -overlayTop())
        overlay().dispatchTouchEvent(event)
        event.recycle()
        letPass(FRAME.toMillis())
    }

    private fun tapTheBubble() {
        press(bubbleCenter())
        lift()
        letPass(600)
        assertTrue(isRecording())
        assertFalse(isIdleBubble())
    }

    private fun recordThenCancel() {
        tapTheBubble()
        cancelFromNotification()
        assertFalse(isRecording())
    }

    private fun moveHomeTo(yFraction: Float) {
        settings.saveBubblePlacement(DockedEdge.RIGHT, isLandscape = false, yFraction)
        // Saving the appearance is what tells the service to look at its settings again.
        settings.saveBubbleAppearance(1f, BubbleSize.Default, showLivePreview = true)
        letPass(1_500)
    }

    private fun cancelFromNotification() {
        val notification: Notification = shadowOf(service).lastForegroundNotification
        val cancel = notification.actions.single { it.title == "Cancel" }
        service.onStartCommand(shadowOf(cancel.actionIntent).savedIntent, 0, 1)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun dragTheBubbleOntoTheSnoozeBar() {
        val (_, y) = bubbleCenter()
        press(bubbleCenter())
        val steps = 20
        repeat(steps) { moveBy(-300f / steps, (screenHeight() - dp(90) - y) / steps) }
        letPass(300)
        moveBy(0f, 0f)
        moveBy(0f, 0f)
    }

    /** A keyboard that takes touches from [top] down to the bottom of the screen. */
    private fun showKeyboard(top: Int) {
        val keyboard = AccessibilityWindowInfo.obtain()
        shadowOf(keyboard).setType(AccessibilityWindowInfo.TYPE_INPUT_METHOD)
        shadowOf(keyboard).setBoundsInScreen(Rect(0, top, screenWidth(), screenHeight()))
        shadowOf(service).setWindows(listOf(keyboard))
        service.onAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
    }

    private fun focusATextField() {
        val field = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT
            packageName = "some.other.app"
        }
        service.onCreateInputMethod().onStartInput(field, false)
    }

    private fun switchTo(qualifiers: String) {
        RuntimeEnvironment.setQualifiers("+$qualifiers")
        service.onConfigurationChanged(Configuration(service.resources.configuration))
        letPass(FRAME.toMillis())
    }

    /** Fills its buffers no faster than a real microphone, or it would flood the main thread. */
    private object QuietRoom : ShadowAudioRecord.AudioRecordSource {
        override fun readInByteArray(audio: ByteArray, offset: Int, size: Int, isBlocking: Boolean): Int = try {
            Thread.sleep(100)
            audio.fill(0, offset, offset + size)
            size
        } catch (_: InterruptedException) {
            0
        }
    }

    private companion object {
        val FRAME: Duration = Duration.ofMillis(16)
        const val KEYBOARD_TOP = 1_100
    }
}
