package com.dian.devicecheck

import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

internal class ProbeLog(private val report: JSONObject, private val status: (String) -> Unit) {
    private val checks = JSONArray().also { report.put("checks", it) }

    fun check(name: String, assertion: () -> Unit) {
        status("START $name")
        val start = SystemClock.elapsedRealtime()
        assertion()
        checks.put(
            JSONObject()
                .put("name", name)
                .put("status", "passed")
                .put("elapsed_ms", SystemClock.elapsedRealtime() - start)
        )
        status("PASS $name")
    }
}
