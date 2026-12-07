package com.mylo.vision.sample.nid

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.clarivision.verify.ClariVisionVerifyClient
import com.clarivision.verify.SessionState
import com.clarivision.verify.VerificationStatus
import com.clarivision.verify.VerifyException
import com.clarivision.verify.VerifySession
import com.clarivision.verify.VerifySide
import com.mylo.vision.nid.NationalIdCapture
import com.mylo.vision.nid.NationalIdSide
import com.mylo.vision.sample.BuildConfig
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/*
 * The NID check as one flow: scan the front, scan the back, then the ClariVision server verifies both
 * sides and the result is shown. Stand-in for mylo-workspace's NIDCheckViewModel (survives rotation,
 * same capture events), extended with the verification step.
 *
 * Server round-trip, as a real app would do it:
 *   1. the backend creates a session (here DemoBackend, with the demo API key) → id + upload token;
 *   2. the app uploads both sides with the token (ClariVisionVerifyClient) and gets a status only;
 *   3. retake_required → photograph the named side(s) again, upload them to the same session;
 *   4. done → the backend reads the result (here DemoBackend again); failed/expired → a new session.
 */

internal enum class NidStep { FRONT, BACK, VERIFY }

/** Where the server round-trip is, in the words the verifying screen shows. */
internal enum class VerifyStage(val title: String) {
    CONNECTING("Opening a session"),
    UPLOADING("Uploading the photos"),
    READING("Reading and checking the card"),
}

internal sealed interface Verification {
    data object Idle : Verification
    data class Running(val stage: VerifyStage) : Verification
    /** The server asks for new photos of [sides] in the same session. */
    data class Retake(val message: String, val sides: List<VerifySide>, val attemptsLeft: Int) : Verification
    data class Done(val report: NidReport) : Verification
    data class Failed(val message: String) : Verification
}

internal data class NidCheckState(
    val step: NidStep = NidStep.FRONT,
    val isCapturing: Boolean = false,
    val front: NationalIdCapture? = null,
    val back: NationalIdCapture? = null,
    val autoCapture: Boolean = true,
    val lastError: String? = null,
    val serverUrl: String = BuildConfig.VERIFY_BASE_URL,
    val verification: Verification = Verification.Idle,
    /** The open server session (id + upload token), kept across retakes; null before the first upload. */
    val session: VerifySession? = null,
    /** Sides being photographed again for the open session; uploaded once all are captured. */
    val retaking: List<VerifySide> = emptyList(),
) {
    val isVerifying: Boolean get() = verification is Verification.Running
}

internal class NidCheckModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(NidCheckState())
    val state: StateFlow<NidCheckState> get() = _state.asStateFlow()
    private var job: Job? = null

    // Capture events (same as NIDCheckViewModel).
    fun startCapture() = _state.update { it.copy(isCapturing = true, lastError = null) }

    fun captured(c: NationalIdCapture) {
        val side = if (c.side == NationalIdSide.FRONT) VerifySide.FRONT else VerifySide.BACK
        _state.update {
            val next = if (side == VerifySide.FRONT) it.copy(front = c) else it.copy(back = c)
            next.copy(isCapturing = false)
        }
        val s = state.value
        if (s.retaking.isNotEmpty()) {
            val left = s.retaking - side
            if (left.isEmpty()) {
                _state.update { it.copy(retaking = emptyList(), step = NidStep.VERIFY) }
                upload(s.retaking)
            } else {
                _state.update { it.copy(retaking = left, step = left.first().step) }
            }
        } else if (side == VerifySide.FRONT) {
            _state.update { it.copy(step = NidStep.BACK) }
        } else {
            _state.update { it.copy(step = NidStep.VERIFY) }
            verify() // both sides in hand: verification is the next step, not a separate action
        }
    }

    fun failed(message: String) = _state.update { it.copy(isCapturing = false, lastError = message) }
    fun setAutoCapture(on: Boolean) = _state.update { it.copy(autoCapture = on) }

    /** Retake the back only, keeping the front (before the server has asked for anything). */
    fun retakeBack() {
        job?.cancel()
        _state.update { it.copy(step = NidStep.BACK, back = null, verification = Verification.Idle, lastError = null) }
    }

    /** The server asked for new photos ([Verification.Retake]): capture those sides again. */
    fun startRetake() {
        val retake = state.value.verification as? Verification.Retake ?: return
        _state.update {
            it.copy(
                retaking = retake.sides,
                step = retake.sides.first().step,
                front = if (VerifySide.FRONT in retake.sides) null else it.front,
                back = if (VerifySide.BACK in retake.sides) null else it.back,
                verification = Verification.Idle,
                lastError = null,
            )
        }
    }

    /** Back to the first step; keeps the capture mode and the server address. The session is dropped. */
    fun restart() {
        job?.cancel()
        _state.update { NidCheckState(autoCapture = it.autoCapture, serverUrl = it.serverUrl) }
    }

    // Verification.
    fun setServerUrl(url: String) = _state.update { it.copy(serverUrl = url, session = null) }

    /** Uploads both sides: to the open session, or to a new one. */
    fun verify() = upload(VerifySide.entries)

    private fun upload(sides: List<VerifySide>) {
        val s = state.value
        val front = s.front?.bytes ?: return
        val back = s.back?.bytes ?: return
        val url = s.serverUrl.trim()
        job?.cancel()
        setVerification(Verification.Running(VerifyStage.CONNECTING))
        job = viewModelScope.launch {
            val outcome = try {
                if (BuildConfig.DEMO_API_KEY.isBlank()) {
                    Verification.Failed(DemoBackend.MISSING_KEY)
                } else {
                    val backend = DemoBackend(url, BuildConfig.DEMO_API_KEY, verifyEngine(getApplication()))
                    val result = try {
                        send(url, backend, s.session, sides, front, back)
                    } catch (e: VerifyException.Http) {
                        if (!e.sessionUnusable || s.session == null) throw e
                        // The open session expired or ended meanwhile: start a new one with both photos.
                        send(url, backend, null, VerifySide.entries, front, back)
                    }
                    outcome(backend, result)
                }
            } catch (e: VerifyException.Timeout) {
                Verification.Failed("The server took too long. Is its worker running?")
            } catch (e: VerifyException.Network) {
                Verification.Failed("Could not reach $url. Check the address and that the server is running.")
            } catch (e: VerifyException.Http) {
                Verification.Failed(httpMessage(e))
            } catch (e: IllegalArgumentException) {
                Verification.Failed("“$url” is not a valid server address.")
            }
            setVerification(outcome)
        }
    }

    /** Creates a session when there is none, then uploads [sides] to it with its upload token. */
    private suspend fun send(
        url: String,
        backend: DemoBackend,
        open: VerifySession?,
        sides: List<VerifySide>,
        front: ByteArray,
        back: ByteArray,
    ): SessionState {
        val session = open ?: backend.createSession().also { created -> _state.update { it.copy(session = created) } }
        setVerification(Verification.Running(VerifyStage.UPLOADING))
        val onStatus = { status: VerificationStatus ->
            if (status == VerificationStatus.PROCESSING) setVerification(Verification.Running(VerifyStage.READING))
        }
        return ClariVisionVerifyClient(url, verifyEngine(getApplication())).use { client ->
            if (sides.size == 1) {
                val side = sides.single()
                client.retake(session, side, if (side == VerifySide.FRONT) front else back, onStatus)
            } else {
                client.verify(session, front, back, onStatus)
            }
        }
    }

    /** What the phone learnt (status only) → what the screen shows. Only "done" needs the backend. */
    private suspend fun outcome(backend: DemoBackend, s: SessionState): Verification = when (s.status) {
        VerificationStatus.DONE -> {
            setVerification(Verification.Running(VerifyStage.READING))
            _state.update { it.copy(session = null) }
            Verification.Done(NidReport.from(backend.result(s.sessionId)))
        }
        VerificationStatus.RETAKE_REQUIRED ->
            Verification.Retake(s.error?.message ?: "Please take the photo again.", s.retakeSides, s.attemptsLeft)
        VerificationStatus.FAILED, VerificationStatus.EXPIRED -> {
            _state.update { it.copy(session = null) } // final: the next try needs a new session
            Verification.Done(NidReport.rejected(s.sessionId, rejectionMessage(s)))
        }
        // awaiting_images (e.g. the queue was down) or a status newer than this sample: try again.
        else -> Verification.Failed(s.error?.message ?: "The server is not ready (${s.status.wire}). Try again.")
    }

    fun cancelVerification() {
        job?.cancel()
        setVerification(Verification.Idle)
    }

    private fun setVerification(v: Verification) = _state.update { it.copy(verification = v) }

    private val VerifySide.step get() = if (this == VerifySide.FRONT) NidStep.FRONT else NidStep.BACK

    private fun rejectionMessage(s: SessionState): String {
        val e = s.error
        return when (e?.code) {
            null -> "The server could not verify this card."
            4003 -> "Too many unclear photos. Start again with a new session."
            4008 -> "The session expired before both photos arrived. Start again."
            3010 -> "This ID card has expired."
            3101 -> "The ID numbers on the front and back do not match."
            else -> e.message
        }
    }

    private fun httpMessage(e: VerifyException.Http) = when (e.errorCode) {
        4001 -> "The server refused the demo API key or upload token. Check clarivision.demoApiKey in local.properties."
        4002 -> "The demo company has no verifications left. Add credit on the server (make credit COMPANY=\"Demo\" AMOUNT=100)."
        4005 -> "The demo company is disabled on the server."
        4009, 4010 -> "Too many verifications at once. Wait a minute and try again."
        else -> e.message ?: "Verification failed."
    }
}
