package com.dian.data

import com.dian.model.FailureKind
import com.dian.model.WorkspaceFailure
import org.json.JSONException

internal inline fun <T> checkedStorage(block: () -> T): T =
    try {
        block()
    } catch (error: java.io.IOException) {
        throw storageFailure(error)
    } catch (error: android.system.ErrnoException) {
        throw storageFailure(error)
    } catch (error: SecurityException) {
        throw storageFailure(error)
    } catch (error: IllegalArgumentException) {
        throw storageFailure(error)
    } catch (error: IllegalStateException) {
        throw storageFailure(error)
    } catch (error: UnsupportedOperationException) {
        throw storageFailure(error)
    }

private fun storageFailure(error: Exception): WorkspaceFailure =
    WorkspaceFailure(FailureKind.STORAGE, error.message ?: error.toString(), error)

internal inline fun <T> checkedProtocol(block: () -> T): T =
    try {
        block()
    } catch (error: JSONException) {
        throw WorkspaceFailure(FailureKind.PROTOCOL, error.message ?: error.toString(), error)
    }
