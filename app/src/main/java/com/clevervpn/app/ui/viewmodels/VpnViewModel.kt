package com.clevervpn.app.ui.viewmodels

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.clevervpn.app.ui.common.ActivationState
import com.clevervpn.app.ui.common.switchChecked
import com.clevervpn.app.ui.repository.VpnRepository
import com.clevervpn.kit.VpnClient
import com.clevervpn.kit.common.CleverVpnError
import com.clevervpn.kit.common.ConnInfo
import com.clevervpn.kit.common.Line
import com.clevervpn.kit.common.LogLine
import com.clevervpn.kit.common.Protocol
import com.clevervpn.kit.common.Split
import com.clevervpn.kit.common.Status
import com.clevervpn.kit.common.Traffic
import com.clevervpn.kit.common.UserInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

class VpnViewModel: ViewModel() {

    private val _activationInFlight = MutableStateFlow(false)
    private val _activationError = MutableStateFlow<CleverVpnError?>(null)
    private val _deactivationInFlight = MutableStateFlow(false)
    private val _deactivationFailed = MutableStateFlow(false)
    private val activationGate = AtomicBoolean(false)
    private val deactivationGate = AtomicBoolean(false)

    private val _privacyState: MutableStateFlow<Boolean> = MutableStateFlow(false)
    private val _notificationPermissionPrompted: MutableStateFlow<Boolean> = MutableStateFlow(
        VpnRepository.isNotificationPermissionPrompted()
    )
    fun updatePrivacyState(state: Boolean? = null) {
        viewModelScope.launch {

            withContext(Dispatchers.IO) {
                if (state != null) {
                    VpnRepository.setPrivacyState(state)
                }
                _privacyState.value = VpnRepository.getPrivacyState()
            }
        }
    }


    val vpnState = VpnClient.instance.statusFlow
    val trafficState: StateFlow<Traffic?> = VpnClient.instance.trafficFlow
    val logState: StateFlow<List<LogLine>> = VpnClient.instance.logFlow
    val connInfoState: StateFlow<ConnInfo?> = VpnClient.instance.connInfoFlow
    val linesState: StateFlow<List<Line>> = VpnClient.instance.lines
    val userInfoState: StateFlow<UserInfo?> = VpnClient.instance.userInfo
    val startedAtState: StateFlow<Long?> = VpnClient.instance.startedAtFlow
    val activatedState: StateFlow<ActivationState> = combine(userInfoState, _activationInFlight) { userInfo, inFlight ->
        when {
            inFlight -> ActivationState.ACTIVATING
            userInfo?.activated == true -> ActivationState.ACTIVATED
            else -> ActivationState.DEACTIVATED
        }
    }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = if (userInfoState.value?.activated == true) {
                ActivationState.ACTIVATED
            } else {
                ActivationState.DEACTIVATED
            },
        )
    val activationError: StateFlow<CleverVpnError?> = _activationError.asStateFlow()
    val deactivationInFlight: StateFlow<Boolean> = _deactivationInFlight.asStateFlow()
    val deactivationFailed: StateFlow<Boolean> = _deactivationFailed.asStateFlow()
    val lastErrorState = VpnClient.instance.errorFlow
    val privacySate: StateFlow<Boolean> = _privacyState.asStateFlow()
    val notificationPermissionPrompted: StateFlow<Boolean> = _notificationPermissionPrompted.asStateFlow()

    fun clearLastError() {
        VpnClient.instance.clearError()
    }

    fun markNotificationPermissionPrompted() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                VpnRepository.setNotificationPermissionPrompted(true)
                _notificationPermissionPrompted.value = true
            }
        }
    }

    fun refreshLines() {
        VpnClient.instance.refreshLines()
    }

    fun onLineSelected(lineId: Int?) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                VpnClient.instance.updateLine(lineId)
            }
        }
    }

    fun subscribeTraffic() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                VpnClient.instance.subscribeTraffic()
            }
        }
    }

    fun unsubscribeTraffic() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                VpnClient.instance.unsubscribeTraffic()
            }
        }
    }

    fun subscribeLogs() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                VpnClient.instance.subscribeLogs()
            }
        }
    }

    fun unsubscribeLogs() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                VpnClient.instance.unsubscribeLogs()
            }
        }
    }

    fun updateProtocolType(protocolType: Protocol) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                VpnClient.instance.updateProtocolType(protocolType)
            }
        }
    }

    fun updateSplitInfo(splitInfo: Split) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                VpnClient.instance.updateSplitInfo(splitInfo)
            }
        }
    }

    fun activate(key: String) {
        if (!activationGate.compareAndSet(false, true)) {
            return
        }
        _activationInFlight.value = true
        _activationError.value = null

        viewModelScope.launch {
            var activationSucceeded = false
            try {
                val result = withContext(Dispatchers.IO) {
                    VpnClient.instance.activate(key)
                }
                when {
                    result != null -> reportActivationFailure(result)
                    VpnClient.instance.userInfo.value?.activated != true -> {
                        reportActivationFailure(
                            CleverVpnError.UnknownApiError("activation finished without an activated user")
                        )
                    }
                    else -> activationSucceeded = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportActivationFailure(CleverVpnError.OtherError(e), e)
            } finally {
                _activationInFlight.value = false
                activationGate.set(false)
            }

            if (activationSucceeded) {
                try {
                    withContext(Dispatchers.IO) {
                        VpnClient.instance.updateProtocolType(Protocol.AUTO)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 激活已经成功；协议复位失败不能把界面改回失败，也不能丢掉已保存的激活。
                    Log.w(TAG, "Failed to reset protocol after activation", e)
                }
            }
        }
    }

    fun deactivate() {
        if (!deactivationGate.compareAndSet(false, true)) {
            return
        }
        _deactivationInFlight.value = true
        _deactivationFailed.value = false

        viewModelScope.launch {
            try {
                val deactivated = withContext(Dispatchers.IO) {
                    if (!stopVpnBeforeDeactivation()) {
                        return@withContext false
                    }
                    VpnClient.instance.deactivate()
                    true
                }
                if (deactivated) {
                    _activationError.value = null
                } else {
                    _deactivationFailed.value = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _deactivationFailed.value = true
                Log.w(TAG, "Deactivation failed", e)
            } finally {
                _deactivationInFlight.value = false
                deactivationGate.set(false)
            }
        }
    }

    private suspend fun stopVpnBeforeDeactivation(): Boolean {
        val current = vpnState.value
        if (current == Status.Stopped) {
            return true
        }
        val stopped = withTimeoutOrNull(VPN_STOP_TIMEOUT_MS) {
            if (current != Status.Stopping) {
                VpnClient.instance.stop()
            }
            vpnState.first { it == Status.Stopped }
        } != null
        if (!stopped) {
            Log.w(TAG, "VPN did not stop within ${VPN_STOP_TIMEOUT_MS}ms; activation kept")
        }
        return stopped
    }

    private fun reportActivationFailure(error: CleverVpnError, cause: Throwable? = null) {
        _activationError.value = error
        val message = "Activation failed (${error::class.simpleName}): ${error.message}"
        if (cause == null) {
            Log.w(TAG, message)
        } else {
            Log.w(TAG, message, cause)
        }
    }

    fun onVpnSwitch(on: Boolean) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                if (on) {
                    if (!vpnState.value.switchChecked()) {
                        VpnClient.instance.start()
                    }
                } else {
                    VpnClient.instance.stop()
                }
            }
        }
    }

    // fun bindActivity(activity: ComponentActivity){
    //     VpnClient.instance.bindActivity(activity)
    // }

    init {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                refreshLines()
                updatePrivacyState()
            }
        }
    }

    companion object {
        private const val TAG = "VpnViewModel"
        private const val VPN_STOP_TIMEOUT_MS = 10_000L
    }
}
