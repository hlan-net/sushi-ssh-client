package net.hlan.sushi.firstplay

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import net.hlan.sushi.Play
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FirstPlayViewModelTest {

    private class FakeStore : FirstPlayStore {
        val plays = mutableListOf<Play>()
        var host: FirstPlayHost? = FirstPlayHost("local", "Local shell")
        var failSaving = false

        override val playDescription = "description"

        override suspend fun findPlay(name: String): Play? = plays.firstOrNull { it.name == name }

        override suspend fun savePlay(play: Play): Play {
            check(!failSaving) { "disk full" }
            val stored = if (play.id == 0L) play.copy(id = plays.size + 1L) else play
            plays.removeAll { it.id == stored.id }
            plays.add(stored)
            return stored
        }

        override suspend fun localHost(): FirstPlayHost? = host
    }

    private val store = FakeStore()
    private val vm by lazy { FirstPlayViewModel(store) }
    private val state get() = vm.state.value

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun nextEvent(): FirstPlayEvent? = runBlocking {
        withTimeoutOrNull(1_000) { vm.events.first() }
    }

    @Test
    fun clickingThrough_savesAnInteractiveUptimePlay_andRunsItOnTheLocalShell() {
        vm.next()
        vm.create()

        val play = store.plays.single()
        assertEquals("Uptime", play.name)
        assertEquals("uptime", play.scriptTemplate)
        assertTrue(play.interactive)
        assertFalse(play.managed)
        assertEquals(FirstPlayStep.RUN, state.step)

        vm.runPlay()

        assertEquals(FirstPlayEvent.RunInTerminal("local", "Uptime"), nextEvent())
        assertEquals(FirstPlayStep.DONE, state.step)
    }

    @Test
    fun runAgain_fromTheLastStep_opensTheTerminalAgain() {
        vm.next()
        vm.create()
        vm.runPlay()
        nextEvent()

        vm.runPlay()

        assertEquals(FirstPlayEvent.RunInTerminal("local", "Uptime"), nextEvent())
    }

    @Test
    fun blankName_isRejected() {
        vm.next()
        vm.setName("  ")
        vm.create()

        assertTrue(state.nameMissing)
        assertEquals(FirstPlayStep.CREATE, state.step)
        assertTrue(store.plays.isEmpty())
    }

    @Test
    fun playFromAnEarlierRun_isOfferedFirst_andUsedOnTheSecondTap() {
        store.plays.add(Play(5, "Uptime", "mine", "uptime", interactive = true))
        vm.next()

        vm.create()
        assertEquals(ExistingPlay.SAME, state.existing)
        assertEquals(FirstPlayStep.CREATE, state.step)

        vm.create()
        assertEquals(FirstPlayStep.RUN, state.step)
        assertEquals("mine", store.plays.single().description)
    }

    @Test
    fun anotherPlayWithTheName_isNeverTouched() {
        val other = Play(5, "Uptime", "", "rm notes.txt", interactive = true)
        store.plays.add(other)
        vm.next()

        vm.create()
        vm.create()

        assertEquals(ExistingPlay.DIFFERENT, state.existing)
        assertEquals(FirstPlayStep.CREATE, state.step)
        assertEquals(listOf(other), store.plays)

        vm.setName("Uptime 2")
        assertEquals(ExistingPlay.NONE, state.existing)
        vm.create()
        assertEquals(FirstPlayStep.RUN, state.step)
        assertEquals(2, store.plays.size)
    }

    @Test
    fun goingBackAndRenaming_changesTheSamePlay() {
        vm.next()
        vm.create()
        vm.back()
        vm.setName("How long")
        vm.create()

        assertEquals("How long", store.plays.single().name)
        assertEquals(FirstPlayStep.RUN, state.step)
    }

    @Test
    fun failedSave_isReported_andCanBeRetried() {
        store.failSaving = true
        vm.next()
        vm.create()

        assertTrue(state.saveFailed)
        assertFalse(state.isSaving)
        assertEquals(FirstPlayStep.CREATE, state.step)

        store.failSaving = false
        vm.create()
        assertFalse(state.saveFailed)
        assertEquals(FirstPlayStep.RUN, state.step)
    }

    @Test
    fun withoutALocalShellHost_nothingRuns() {
        store.host = null
        vm.next()
        vm.create()

        vm.runPlay()

        assertNull(state.host)
        assertEquals(FirstPlayStep.RUN, state.step)
    }

    @Test
    fun back_onTheFirstStep_closesTheWizard() {
        vm.back()

        assertEquals(FirstPlayEvent.Close, nextEvent())
    }
}
