package com.example.gpsroutesim

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * MainActivity 와 MockLocationService 가 같은 프로세스 안에서
 * 시뮬레이션 요청/상태를 주고받는 버스.
 */
object SimulationBus {
    val state = MutableStateFlow(SimState())

    @Volatile
    var pendingRequest: SimulationRequest? = null
}
