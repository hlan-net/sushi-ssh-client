package net.hlan.sushi

import android.content.Intent
import android.graphics.Rect
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.contrib.RecyclerViewActions
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager2.widget.ViewPager2
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.not
import org.hamcrest.Matchers.isEmptyOrNullString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
class DeviceQaSuiteTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Before
    fun clearState() {
        RuntimePermissions.grantAll()
        wakeAndUnlock()
        // Dismiss any crash dialogs or left-over password prompts that would block the next
        // test's ActivityScenario from reaching RESUMED state. BACK first to close the dialog,
        // HOME last to land on a neutral foreground; after HOME a BACK would only hit the
        // launcher. executeShellCommand is asynchronous, so each keyevent needs its own settle
        // delay -- closing the descriptor does not wait for the command to finish.
        repeat(2) {
            instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK").close()
            Thread.sleep(200)
        }
        instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_HOME").close()
        Thread.sleep(300)
        // Disable autofill to prevent Google Password Manager from stealing focus.
        instrumentation.uiAutomation.executeShellCommand(
            "settings put secure autofill_service null"
        ).close()
        Thread.sleep(500)

        val context = instrumentation.targetContext
        SecurePrefs.get(context).edit().clear().commit()
        context.getSharedPreferences("sushi_console_logs", android.content.Context.MODE_PRIVATE)
            .edit()
            .remove("latest_log")
            .commit()
        PhraseDatabaseHelper.resetInstance()
        PlayDatabaseHelper.resetInstance()
        context.deleteDatabase("sushi_phrases.db")
        context.deleteDatabase("sushi_plays.db")
        SshKnownHosts.file(context).delete()
    }

    @Test
    fun fullTapThroughNonExternalFlows() {
        val hostAlias = "QA Host"
        val hostValue = "qa-host.local"

        // MainActivity — verify status text and settings button
        launchActivity(MainActivity::class.java).use {
            onView(withId(R.id.session_status_text))
                .check(matches(withText(not(isEmptyOrNullString()))))
            onView(withId(R.id.main_settings_button)).perform(scrollTo()).check(matches(isDisplayed()))
        }

        // SettingsActivity — verify title and SSH page generate-key button
        launchActivity(SettingsActivity::class.java).use { scenario ->
            onView(withId(R.id.settings_title))
                .check(matches(withText(not(isEmptyOrNullString()))))
            // Select the page directly rather than tapping the "SSH" tab. The tap starts a pager
            // animation the test did not wait for, so on the Nokia T10 the assertion ran while the
            // SSH page was still a full page to the right: the button reported VISIBLE at 740x60
            // with a visible rect of x=740..1480 on an 800 px wide screen. setCurrentItem without
            // smooth scrolling lands the page before the next assertion.
            selectSettingsPage(scenario, SETTINGS_PAGE_SSH)
            scrollIntoView(scenario, R.id.quick_generate_key_button)
            onView(withId(R.id.quick_generate_key_button)).check(matches(isDisplayed()))
        }

        // HostsActivity — verify title and FAB
        launchActivity(HostsActivity::class.java).use {
            onView(withId(R.id.hosts_title))
                .check(matches(withText(not(isEmptyOrNullString()))))
            onView(withId(R.id.add_host_fab)).check(matches(isDisplayed()))
        }

        // HostEditActivity — fill in and save a host
        launchActivity(HostEditActivity::class.java).use {
            onView(withId(R.id.host_alias_input)).perform(replaceText(hostAlias))
            onView(withId(R.id.ssh_host_input)).perform(replaceText(hostValue))
            onView(withId(R.id.ssh_port_input)).perform(replaceText("22"))
            onView(withId(R.id.ssh_username_input)).perform(replaceText("qa-user"))
            onView(withId(R.id.ssh_password_input)).perform(replaceText("qa-password"))
            onView(withId(R.id.save_button)).perform(scrollTo(), click())
        }

        // HostsActivity — verify host appears and can be tapped
        launchActivity(HostsActivity::class.java).use { hostsScenario ->
            waitForCondition(hostsScenario) { activity ->
                val recycler = activity.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.hosts_recycler_view)
                recycler.adapter?.itemCount ?: 0 > 0
            }
            onView(withId(R.id.hosts_recycler_view)).perform(
                RecyclerViewActions.actionOnItemAtPosition<androidx.recyclerview.widget.RecyclerView.ViewHolder>(0, click())
            )
        }

        // SettingsActivity — verify quick-generate-key button on SSH tab
        launchActivity(SettingsActivity::class.java).use { scenario ->
            selectSettingsPage(scenario, SETTINGS_PAGE_SSH)
            scrollIntoView(scenario, R.id.quick_generate_key_button)
            onView(withId(R.id.quick_generate_key_button)).check(matches(isDisplayed()))
        }

        // KeysActivity — verify title, status, and generate button
        launchActivity(KeysActivity::class.java).use {
            onView(withId(R.id.keys_title))
                .check(matches(withText(not(isEmptyOrNullString()))))
            onView(withId(R.id.key_status_text))
                .check(matches(withText(not(isEmptyOrNullString()))))
            onView(withId(R.id.generate_key_button)).check(matches(isDisplayed()))
        }

        // SettingsActivity — verify about button
        launchActivity(SettingsActivity::class.java).use {
            onView(withId(R.id.about_button)).check(matches(isDisplayed()))
        }

        // AboutActivity — verify title and github button
        launchActivity(AboutActivity::class.java).use {
            onView(withId(R.id.about_title))
                .check(matches(withText(not(isEmptyOrNullString()))))
            onView(withId(R.id.github_button)).check(matches(isDisplayed()))
        }

        // Verify host was saved via SshSettings
        val context = instrumentation.targetContext
        val sshSettings = SshSettings(context)
        val activeHost = sshSettings.getActiveHostId()?.let { id ->
            sshSettings.getHosts().find { it.id == id }
        }
        assertTrue("Active host should be set", activeHost != null)
        assertTrue("Active host should match saved value",
            activeHost?.host == hostValue)

        // PhrasesActivity — verify title and add button
        launchActivity(PhrasesActivity::class.java).use {
            onView(withId(R.id.phrases_title))
                .check(matches(withText(not(isEmptyOrNullString()))))
            onView(withId(R.id.add_phrase_button)).check(matches(isDisplayed()))
        }
    }

    @Test
    fun keyGenerationCreatesManagedPhrasesAndPhraseCanBeSelectedInMainUi() {
        val context = instrumentation.targetContext
        val sshSettings = SshSettings(context)
        val db = PhraseDatabaseHelper.getInstance(context)
        val playDb = PlayDatabaseHelper.getInstance(context)

        launchActivity(KeysActivity::class.java).use {
            onView(withId(R.id.generate_key_button)).perform(click())
            // Key generation now prompts for an optional passphrase first; confirm with it
            // left blank (an explicit, supported "no passphrase" choice) to proceed.
            onView(withText(R.string.key_passphrase_confirm)).perform(click())

            waitUntil(
                timeoutMs = 20_000,
                timeoutMessage = "Key generation did not create managed phrases"
            ) {
                sshSettings.getPrivateKey().orEmpty().isNotBlank() &&
                    sshSettings.getPublicKey().orEmpty().isNotBlank() &&
                    db.getPhraseByName(PHRASE_INSTALL_KEY) != null &&
                    db.getPhraseByName(PHRASE_REMOVE_SUSHI_KEYS) != null &&
                    playDb.getPlayByName("Install SSH Key") != null &&
                    playDb.getPlayByName("Reboot Host") != null
            }
        }

        val removePhrase = db.getPhraseByName(PHRASE_REMOVE_SUSHI_KEYS)
        assertTrue("Remove Sushi SSH Keys phrase should exist", removePhrase != null)
        val removePhraseCommand = removePhrase?.command.orEmpty()
        assertTrue("Remove Sushi SSH Keys command should not be blank", removePhraseCommand.isNotBlank())

        val installPlay = playDb.getPlayByName("Install SSH Key")
        assertTrue("Install SSH Key play should exist", installPlay != null)
        assertTrue(
            "Install SSH Key play should avoid duplicates",
            installPlay?.scriptTemplate.orEmpty().contains("grep -Fqx")
        )

        val rebootPlay = playDb.getPlayByName("Reboot Host")
        assertTrue("Reboot Host play should exist", rebootPlay != null)
        assertTrue("Reboot Host play should actually reboot", rebootPlay?.scriptTemplate == RebootHostPlay.SCRIPT)

        launchActivity(PhrasesActivity::class.java).use { phrasesScenario ->
            waitForCondition(phrasesScenario) { activity ->
                val recycler = activity.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.phrases_recycler_view)
                recycler.adapter?.itemCount ?: 0 >= 2
            }

            onView(withId(R.id.phrases_recycler_view)).perform(
                RecyclerViewActions.actionOnItem<androidx.recyclerview.widget.RecyclerView.ViewHolder>(
                    hasDescendant(withText(PHRASE_REMOVE_SUSHI_KEYS)), click()
                )
            )
        }
    }

    @Test
    fun localShellHostIsSeededAndAppearsInHostList() {
        val context = instrumentation.targetContext
        // clearState() wiped prefs; re-seed as Application.onCreate() would on first launch.
        SshSettings(context).seedLocalHostIfMissing()

        val sshSettings = SshSettings(context)
        val localHosts = sshSettings.getHosts().filter { it.kind == HostKind.LOCAL }
        assertTrue("At least one LOCAL host should exist after seeding", localHosts.isNotEmpty())
        assertTrue(
            "Seeded LOCAL host alias should not be blank",
            localHosts.first().alias.isNotBlank()
        )

        // Verify the seeded host appears in HostsActivity list
        launchActivity(HostsActivity::class.java).use { scenario ->
            waitForCondition(scenario) { activity ->
                val recycler = activity.findViewById<androidx.recyclerview.widget.RecyclerView>(
                    R.id.hosts_recycler_view
                )
                recycler.adapter?.itemCount ?: 0 > 0
            }
            onView(withId(R.id.hosts_recycler_view))
                .check(matches(isDisplayed()))
        }
    }

    @Test
    fun localHostEditShowsOnlyAliasField() {
        val context = instrumentation.targetContext
        SshSettings(context).seedLocalHostIfMissing()

        val localHost = SshSettings(context).getHosts().first { it.kind == HostKind.LOCAL }
        val intent = Intent(context, HostEditActivity::class.java)
            .putExtra(HostEditActivity.EXTRA_HOST_ID, localHost.id)

        launchActivity<HostEditActivity>(intent).use { scenario ->
            // Alias field must be visible and editable
            onView(withId(R.id.host_alias_input)).check(matches(isDisplayed()))

            // SSH-specific fields must be hidden for LOCAL hosts
            onView(withId(R.id.ssh_host_layout)).check(matches(not(isDisplayed())))
            onView(withId(R.id.ssh_port_layout)).check(matches(not(isDisplayed())))
            onView(withId(R.id.ssh_username_layout)).check(matches(not(isDisplayed())))
            onView(withId(R.id.ssh_password_layout)).check(matches(not(isDisplayed())))
            onView(withId(R.id.auth_preference_layout)).check(matches(not(isDisplayed())))
            onView(withId(R.id.startup_command_layout)).check(matches(not(isDisplayed())))
            onView(withId(R.id.jump_enabled_switch)).check(matches(not(isDisplayed())))

            // Delete button must be hidden so the synthetic host cannot be removed
            onView(withId(R.id.delete_button)).check(matches(not(isDisplayed())))
        }
    }

    /**
     * Host keys are stored under the `host:port` alias set by `configureSession`, but the
     * HOST_KEY_MISMATCH banner's "View host key" action passes the bare host. If the screen
     * filters on an exact match the user always lands on the empty state.
     */
    @Test
    fun hostKeysScreenShowsEntryStoredUnderHostPortAlias() {
        val context = instrumentation.targetContext
        val jsch = JSch()
        val blob = generatePublicKeyBlob(jsch)
        val entry = "$HOST_KEY_ALIAS ssh-rsa ${Base64.encodeToString(blob, Base64.NO_WRAP)}\n"
        // java.io rather than File.writeText(): kotlin.io.FilesKt is stripped from the minified
        // APK this suite runs against, since no app code pulls it in.
        FileOutputStream(SshKnownHosts.file(context)).use { out ->
            out.write(entry.toByteArray(Charsets.UTF_8))
        }

        // Control: prove the seeded entry really parses back out under the host:port alias, so a
        // failure below can only mean the screen's filter rejected it.
        val storedKeys = SshKnownHosts.attach(JSch(), SshKnownHosts.file(context)).hostKey.orEmpty()
        assertEquals("seeded entry should parse back out of known_hosts", 1, storedKeys.size)
        assertEquals("entry is stored under the host:port alias", HOST_KEY_ALIAS, storedKeys[0].host)

        val intent = Intent(context, HostKeysActivity::class.java)
            // TerminalActivity passes config.host, without the port.
            .putExtra(HostKeysActivity.EXTRA_HOST_FILTER, HOST_KEY_HOST)

        launchActivity<HostKeysActivity>(intent).use { scenario ->
            waitForCondition(scenario) { activity ->
                activity.findViewById<androidx.recyclerview.widget.RecyclerView>(
                    R.id.host_keys_recycler_view
                ).adapter?.itemCount ?: 0 > 0
            }
            onView(withId(R.id.host_keys_recycler_view)).check(matches(isDisplayed()))
            onView(withId(R.id.empty_host_keys_text)).check(matches(not(isDisplayed())))
        }
    }

    /**
     * `promptPassword` returning true while `getPassword()` returns null makes JSch raise
     * `JSchAuthCancelException` ("Auth cancel") instead of a plain "Auth fail" on a rejected
     * password — which `classifyException` reports as a public-key failure. That misleads every
     * password-only host, including ones that never touch host keys or passphrases.
     */
    @Test
    fun promptPasswordDoesNotClaimAPasswordItCannotSupply() {
        launchActivity(MainActivity::class.java).use { scenario ->
            var claimedAPassword = true
            var suppliedPassword: String? = "unset"
            scenario.onActivity { activity ->
                val userInfo = DialogUserInfo(
                    activity = activity,
                    targetLabel = HOST_KEY_HOST,
                    passphraseCache = KeyPassphraseCache(activity)
                )
                claimedAPassword = userInfo.promptPassword("Password:")
                suppliedPassword = userInfo.password
            }
            assertFalse(
                "promptPassword must return false when getPassword() has nothing to return " +
                    "(supplied: $suppliedPassword)",
                claimedAPassword
            )
        }
    }

    /** RSA-1024 keeps generation fast on low-end test devices; only the blob shape matters here. */
    private fun generatePublicKeyBlob(jsch: JSch): ByteArray =
        KeyPair.genKeyPair(jsch, KeyPair.RSA, 1024).publicKeyBlob

    private fun <T : AppCompatActivity> launchActivity(
        activityClass: Class<T>
    ): ActivityScenario<T> {
        wakeAndUnlock()
        Thread.sleep(400)
        val scenario = ActivityScenario.launch(activityClass)
        scenario.onActivity { activity ->
            activity.window.addFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        // Wait for the activity to gain window focus, re-dismissing keyguard if needed.
        val deadline = System.currentTimeMillis() + 5_000
        var hasFocus = false
        while (System.currentTimeMillis() < deadline) {
            scenario.onActivity { activity -> hasFocus = activity.hasWindowFocus() }
            if (hasFocus) return scenario
            wakeAndUnlock()
            Thread.sleep(250)
        }
        assumeTrue("Device did not grant window focus (headless emulator or locked screen)", hasFocus)
        return scenario
    }

    private inline fun <reified T : AppCompatActivity> launchActivity(
        intent: Intent
    ): ActivityScenario<T> {
        wakeAndUnlock()
        Thread.sleep(400)
        val scenario = ActivityScenario.launch<T>(intent)
        scenario.onActivity { activity ->
            activity.window.addFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        // Wait for the activity to gain window focus, re-dismissing keyguard if needed.
        val deadline = System.currentTimeMillis() + 5_000
        var hasFocus = false
        while (System.currentTimeMillis() < deadline) {
            scenario.onActivity { activity -> hasFocus = activity.hasWindowFocus() }
            if (hasFocus) return scenario
            wakeAndUnlock()
            Thread.sleep(250)
        }
        assumeTrue("Device did not grant window focus (headless emulator or locked screen)", hasFocus)
        return scenario
    }

    /**
     * Scrolls a view into the visible area using the activity's ScrollView.
     * Espresso's scrollTo() doesn't work for views inside ViewPager2 pages,
     * so we scroll programmatically via onActivity.
     *
     * `requestChildFocus` only asks the view's immediate parent, which in these layouts is a
     * plain container that cannot scroll, so on a screen tall enough for the button the call was
     * a no-op that happened to look correct. `requestRectangleOnScreen` walks the whole parent
     * chain up to the ScrollView that can. The wait afterwards is what makes the assertion honest:
     * the scroll lands on the next layout pass, and checking visibility before it does is a race
     * that resolves differently on a tablet than on a phone.
     */
    private fun <T : AppCompatActivity> scrollIntoView(
        scenario: ActivityScenario<T>,
        viewId: Int
    ) {
        scenario.onActivity { activity ->
            val view = activity.findViewById<View>(viewId) ?: return@onActivity
            // requestRectangleOnScreen is a request the parent chain may decline, and an
            // unmeasured view asks for an empty rectangle, which every parent declines. Driving
            // the ScrollView itself is what actually moves the content.
            val scrollView = findScrollAncestor(view)
            if (scrollView != null) {
                scrollView.scrollTo(0, topRelativeTo(view, scrollView))
            }
            view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height), true)
        }
        waitForCondition(scenario, timeoutMessage = { activity ->
            val view = activity.findViewById<View>(viewId)
            val visible = Rect()
            val onScreen = view != null && view.getGlobalVisibleRect(visible)
            "View $viewId never became visible. size=${view?.width}x${view?.height} " +
                "visibleRect=$visible onScreen=$onScreen " +
                "scrollAncestor=${view?.let { findScrollAncestor(it) }?.javaClass?.simpleName} " +
                "scrollY=${view?.let { findScrollAncestor(it) }?.scrollY}"
        }) { activity ->
            val view = activity.findViewById<View>(viewId) ?: return@waitForCondition false
            val visible = Rect()
            view.getGlobalVisibleRect(visible) && !visible.isEmpty
        }
    }

    /** Moves the settings carousel to [pageIndex] without an animation to wait out. */
    private fun <T : AppCompatActivity> selectSettingsPage(
        scenario: ActivityScenario<T>,
        pageIndex: Int
    ) {
        scenario.onActivity { activity ->
            activity.findViewById<ViewPager2>(R.id.settings_view_pager)
                ?.setCurrentItem(pageIndex, false)
        }
        waitForCondition(scenario, timeoutMessage = { activity ->
            val pager = activity.findViewById<ViewPager2>(R.id.settings_view_pager)
            "Settings pager never settled on page $pageIndex, currentItem=${pager?.currentItem}"
        }) { activity ->
            activity.findViewById<ViewPager2>(R.id.settings_view_pager)?.currentItem == pageIndex
        }
    }

    /** Nearest ancestor that can scroll vertically, or null when nothing in the chain can. */
    private fun findScrollAncestor(view: View): ViewGroup? {
        var parent = view.parent
        while (parent is ViewGroup) {
            if (parent is ScrollView || parent is NestedScrollView) {
                return parent
            }
            parent = parent.parent
        }
        return null
    }

    /** Vertical offset of [view] inside [ancestor], summed across the intermediate containers. */
    private fun topRelativeTo(view: View, ancestor: ViewGroup): Int {
        var offset = 0
        var current: View = view
        while (current !== ancestor) {
            offset += current.top
            current = current.parent as? View ?: break
        }
        return offset
    }

    private fun <T : AppCompatActivity> waitForCondition(
        scenario: ActivityScenario<T>,
        timeoutMs: Long = 10_000,
        timeoutMessage: ((T) -> String)? = null,
        condition: (T) -> Boolean
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            var ok = false
            scenario.onActivity { activity ->
                ok = condition(activity)
            }
            if (ok) {
                return
            }
            Thread.sleep(250)
        }
        // "Timed out waiting for condition" names nothing a reader can act on; when the caller
        // can describe the state it was waiting for, that description goes in instead.
        var message = "Timed out waiting for condition"
        if (timeoutMessage != null) {
            scenario.onActivity { activity ->
                message = timeoutMessage(activity)
            }
        }
        throw AssertionError(message)
    }

    private fun waitUntil(
        timeoutMs: Long,
        timeoutMessage: String,
        condition: () -> Boolean
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) {
                return
            }
            Thread.sleep(250)
        }
        throw AssertionError(timeoutMessage)
    }

    private fun wakeAndUnlock() {
        instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
        instrumentation.uiAutomation.executeShellCommand("wm dismiss-keyguard").close()
        instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_MENU").close()
    }

    companion object {
        /** SettingsActivity's carousel order: General, SSH, Gemini, Drive. */
        private const val SETTINGS_PAGE_SSH = 1

        private const val PHRASE_INSTALL_KEY = "Install SSH Key"
        private const val PHRASE_REMOVE_SUSHI_KEYS = "Remove Sushi SSH Keys"

        /** Host keys are stored under the `host:port` alias set by `configureSession`. */
        private const val HOST_KEY_HOST = "qa-host.local"
        private const val HOST_KEY_ALIAS = "$HOST_KEY_HOST:2222"
    }
}
