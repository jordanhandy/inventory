package com.inventory.app.ui.server

import com.inventory.app.server.LanServerState
import com.inventory.app.server.PairingPin
import com.inventory.app.ui.FakeInventoryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ServerViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var repository: FakeInventoryRepository
    private lateinit var serverState: MutableStateFlow<LanServerState>
    private var nowMs = 10_000L
    private var startCalls = 0
    private var stopCalls = 0
    private var nextRegeneratedPin: PairingPin? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        repository = FakeInventoryRepository()
        serverState = MutableStateFlow(LanServerState())
        nowMs = 10_000L
        startCalls = 0
        stopCalls = 0
        nextRegeneratedPin = null
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(): ServerViewModel = ServerViewModel(
        repository = repository,
        serverState = serverState,
        onStartServer = { startCalls++ },
        onStopServer = { stopCalls++ },
        onRegeneratePin = {
            val pin = nextRegeneratedPin
            if (pin != null) {
                serverState.value = serverState.value.copy(
                    pin = pin.pin,
                    pinExpiresAt = pin.expiresAt,
                )
            }
            pin
        },
        clock = { nowMs },
    )

    @Test
    fun setServerEnabled_dispatchesStartAndStopAndReflectsServerState() = runTest(testDispatcher) {
        val vm = createViewModel()
        runCurrent()

        assertFalse(vm.uiState.value.running)
        vm.setServerEnabled(true)
        assertEquals(1, startCalls)
        assertEquals(0, stopCalls)

        serverState.value = LanServerState(
            running = true,
            url = "http://192.168.1.42:8745",
            port = 8745,
            pin = "123456",
            pinExpiresAt = nowMs + 5_000L,
            onWifi = true,
        )
        runCurrent()

        assertTrue(vm.uiState.value.running)
        assertEquals("http://192.168.1.42:8745", vm.uiState.value.url)
        assertEquals("123456", vm.uiState.value.pin)
        assertEquals(5L, vm.uiState.value.pinRemainingSeconds)
        assertEquals("00:05", vm.uiState.value.formattedPinCountdown)
        assertTrue(vm.uiState.value.onWifi)
        assertFalse(vm.uiState.value.pinExpired)

        vm.setServerEnabled(false)
        assertEquals(1, stopCalls)

        serverState.value = LanServerState(running = false, port = 8745)
        runCurrent()
        assertFalse(vm.uiState.value.running)
        assertNull(vm.uiState.value.url)
        assertNull(vm.uiState.value.pin)
        assertEquals(0L, vm.uiState.value.pinRemainingSeconds)
    }

    @Test
    fun countdownTimer_ticksDownToExpiryAndResetsOnRegeneratePin() = runTest(testDispatcher) {
        val vm = createViewModel()
        serverState.value = LanServerState(
            running = true,
            url = "http://192.168.1.42:8745",
            port = 8745,
            pin = "111222",
            pinExpiresAt = nowMs + 3_000L,
            onWifi = true,
        )
        runCurrent()

        assertEquals(3L, vm.uiState.value.pinRemainingSeconds)
        assertEquals("00:03", vm.uiState.value.formattedPinCountdown)

        nowMs += 1_000L
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(2L, vm.uiState.value.pinRemainingSeconds)

        nowMs += 2_000L
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(0L, vm.uiState.value.pinRemainingSeconds)
        assertTrue(vm.uiState.value.pinExpired)

        nextRegeneratedPin = PairingPin(pin = "987654", expiresAt = nowMs + 300_000L)
        vm.regeneratePin()
        runCurrent()

        assertEquals("987654", vm.uiState.value.pin)
        assertEquals(300L, vm.uiState.value.pinRemainingSeconds)
        assertEquals("05:00", vm.uiState.value.formattedPinCountdown)
        assertFalse(vm.uiState.value.pinExpired)
        assertNotNull(vm.uiState.value.statusMessage)
    }

    @Test
    fun regeneratePin_whenServerStopped_surfacesError() = runTest(testDispatcher) {
        val vm = createViewModel()
        runCurrent()

        vm.regeneratePin()
        runCurrent()

        assertEquals("Start the server before regenerating the PIN", vm.uiState.value.errorMessage)
        vm.dismissError()
        assertNull(vm.uiState.value.errorMessage)
    }

    @Test
    fun serverState_capturesWifiWarningAndStartError() = runTest(testDispatcher) {
        val vm = createViewModel()
        serverState.value = LanServerState(
            running = true,
            url = null,
            port = 8745,
            pin = "555666",
            pinExpiresAt = nowMs + 60_000L,
            onWifi = false,
        )
        runCurrent()
        assertTrue(vm.uiState.value.running)
        assertFalse(vm.uiState.value.onWifi)
        assertNull(vm.uiState.value.url)

        serverState.value = LanServerState(
            running = false,
            error = "Address already in use",
        )
        runCurrent()
        assertFalse(vm.uiState.value.running)
        assertEquals("Address already in use", vm.uiState.value.serverError)
    }

    @Test
    fun sessions_observeRevokeSingleAndRevokeAll() = runTest(testDispatcher) {
        val first = repository.createSession("MacBook Safari", "hash-1")
        val second = repository.createSession("Linux Firefox", "hash-2")
        val vm = createViewModel()
        runCurrent()

        assertEquals(2, vm.uiState.value.sessions.size)

        vm.revokeSession(first.id)
        advanceUntilIdle()
        assertEquals(listOf(second.id), vm.uiState.value.sessions.map { it.id })

        vm.revokeAllSessions()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.sessions.isEmpty())
    }

    @Test
    fun revokeSessionFailure_surfacesErrorMessage() = runTest(testDispatcher) {
        val session = repository.createSession("Desktop Chrome", "hash-1")
        val vm = createViewModel()
        runCurrent()

        repository.failNextRevokeSession = IllegalStateException("DB locked")
        vm.revokeSession(session.id)
        advanceUntilIdle()

        assertEquals("DB locked", vm.uiState.value.errorMessage)
        assertEquals(1, vm.uiState.value.sessions.size)
    }
}
