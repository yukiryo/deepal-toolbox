package dev.deepal.toolbox

import dev.deepal.toolbox.autoscale.AutoScaleSwitchStatus
import dev.deepal.toolbox.privilege.PrivilegeAvailability
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeBackendChoicePolicy
import dev.deepal.toolbox.privilege.PrivilegeBackendSelection
import dev.deepal.toolbox.privilege.PrivilegeOperationState
import dev.deepal.toolbox.privilege.PrivilegeBackendAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivilegeBackendChoicePolicyTest {
    @Test fun selectionReadsChangesMadeOnAnotherPageBeforeTheNextClick() {
        var saved = PrivilegeBackend.LOCAL_ADB
        val choice = PrivilegeBackendSelection({ saved }, { target, done -> saved = target; done(AutoScaleSwitchStatus.COMPLETED) })
        saved = PrivilegeBackend.SHIZUKU
        assertTrue(choice.choose(PrivilegeBackend.LOCAL_ADB))
        assertEquals(PrivilegeBackend.LOCAL_ADB, saved)
    }

    @Test fun duplicateOldCompletionCannotFinishANewerSwitch() {
        var saved = PrivilegeBackend.LOCAL_ADB
        val callbacks = mutableListOf<(AutoScaleSwitchStatus) -> Unit>()
        val choice = PrivilegeBackendSelection({ saved }, { target, callback -> saved = target; callbacks += callback })
        choice.choose(PrivilegeBackend.SHIZUKU)
        callbacks[0](AutoScaleSwitchStatus.COMPLETED)
        choice.choose(PrivilegeBackend.LOCAL_ADB)
        callbacks[0](AutoScaleSwitchStatus.FAILED)
        assertTrue("旧回调不能取消当前切换状态", choice.switching)
        callbacks[1](AutoScaleSwitchStatus.COMPLETED)
        assertFalse(choice.switching)
        assertEquals(AutoScaleSwitchStatus.COMPLETED, choice.result)
    }
    @Test fun allActiveSystemOperationsDisableSelectionEvenFromAnotherPage() {
        PrivilegeOperationState.entries.filter { it != PrivilegeOperationState.IDLE }.forEach { state ->
            val options = PrivilegeBackendChoicePolicy.options(
                PrivilegeBackend.SHIZUKU, PrivilegeAvailability.READY, PrivilegeAvailability.READY,
                switching = false, operationState = state
            )
            assertTrue("$state 时所有页面都必须禁用切换", options.none { it.enabled })
        }
    }

    @Test fun unavailableChoiceOffersOnlyItsOwnConfigurationOrAuthorization() {
        assertEquals(PrivilegeBackendAction.CONFIGURE_ADB,
            PrivilegeBackendChoicePolicy.action(PrivilegeBackend.LOCAL_ADB, PrivilegeAvailability.NOT_CONNECTED))
        assertEquals(PrivilegeBackendAction.INSTALL_SHIZUKU,
            PrivilegeBackendChoicePolicy.action(PrivilegeBackend.SHIZUKU, PrivilegeAvailability.NOT_INSTALLED))
        assertEquals(PrivilegeBackendAction.AUTHORIZE_SHIZUKU,
            PrivilegeBackendChoicePolicy.action(PrivilegeBackend.SHIZUKU, PrivilegeAvailability.PERMISSION_REQUIRED))
        assertEquals(PrivilegeBackendAction.START_SHIZUKU,
            PrivilegeBackendChoicePolicy.action(PrivilegeBackend.SHIZUKU, PrivilegeAvailability.NOT_STARTED))
        PrivilegeBackend.entries.forEach { backend ->
            assertEquals(PrivilegeBackendAction.NONE,
                PrivilegeBackendChoicePolicy.action(backend, PrivilegeAvailability.READY))
        }
    }

    @Test fun synchronousSwitchErrorRestoresTheChoiceAndAllowsRetry() {
        var fail = true
        val choice = PrivilegeBackendSelection(
            selected = { PrivilegeBackend.LOCAL_ADB },
            switch = { _, callback -> if (fail) error("start failed") else callback(AutoScaleSwitchStatus.BUSY) }
        )
        assertTrue(choice.choose(PrivilegeBackend.SHIZUKU))
        assertFalse(choice.switching)
        assertEquals(PrivilegeBackend.LOCAL_ADB, choice.displayed)
        assertEquals(AutoScaleSwitchStatus.FAILED, choice.result)
        fail = false
        assertTrue(choice.choose(PrivilegeBackend.SHIZUKU))
    }
    @Test fun selectedBackendIsIndependentFromAvailability() {
        val rows = PrivilegeBackendChoicePolicy.options(
            selected = PrivilegeBackend.SHIZUKU,
            localAdb = PrivilegeAvailability.READY,
            shizuku = PrivilegeAvailability.PERMISSION_REQUIRED,
            switching = false
        )

        assertEquals(listOf(PrivilegeBackend.LOCAL_ADB, PrivilegeBackend.SHIZUKU), rows.map { it.backend })
        assertFalse(rows[0].selected)
        assertTrue(rows[0].available)
        assertTrue(rows[1].selected)
        assertFalse(rows[1].available)
    }

    @Test fun aSwitchDisablesBothOptionsWithoutChangingTheSavedChoice() {
        val rows = PrivilegeBackendChoicePolicy.options(
            selected = PrivilegeBackend.LOCAL_ADB,
            localAdb = PrivilegeAvailability.NOT_CONFIGURED,
            shizuku = PrivilegeAvailability.NOT_STARTED,
            switching = true
        )

        assertTrue(rows.all { !it.enabled })
        assertTrue(rows[0].selected)
        assertFalse(rows[0].available)
    }

    @Test fun switchResultExplainsPausedRecoveryAndFailureSeparately() {
        assertEquals(
            "已切换到 Shizuku；自动缩放等待旧服务恢复后再启动。",
            PrivilegeBackendChoicePolicy.resultMessage(PrivilegeBackend.SHIZUKU, AutoScaleSwitchStatus.OFFLINE_SAVED_PAUSED)
        )
        assertEquals(
            "切换未完成，仍保留当前执行方式（本机 ADB）。",
            PrivilegeBackendChoicePolicy.resultMessage(PrivilegeBackend.LOCAL_ADB, AutoScaleSwitchStatus.FAILED)
        )
    }

    @Test fun clickingStartsTheSwitchImmediatelyAndKeepsUnavailableSavedChoice() {
        var saved = PrivilegeBackend.LOCAL_ADB
        var switchCalls = 0
        var complete: ((AutoScaleSwitchStatus) -> Unit)? = null
        val choice = PrivilegeBackendSelection(
            selected = { saved },
            switch = { target, callback ->
                saved = target
                switchCalls++
                complete = callback
            }
        )

        assertTrue(choice.choose(PrivilegeBackend.SHIZUKU))
        assertEquals(1, switchCalls)
        assertEquals(PrivilegeBackend.SHIZUKU, saved)
        assertTrue(choice.switching)
        assertFalse(choice.choose(PrivilegeBackend.LOCAL_ADB))
        complete!!(AutoScaleSwitchStatus.OFFLINE_SAVED_PAUSED)
        assertFalse(choice.switching)
        assertEquals(PrivilegeBackend.SHIZUKU, choice.displayed)
        assertEquals(AutoScaleSwitchStatus.OFFLINE_SAVED_PAUSED, choice.result)
    }

    @Test fun rejectedSwitchReadsBackTheOriginalSelection() {
        val choice = PrivilegeBackendSelection(
            selected = { PrivilegeBackend.LOCAL_ADB },
            switch = { _, callback -> callback(AutoScaleSwitchStatus.BUSY) }
        )
        assertTrue(choice.choose(PrivilegeBackend.SHIZUKU))
        assertFalse(choice.switching)
        assertEquals(PrivilegeBackend.LOCAL_ADB, choice.displayed)
        assertEquals(AutoScaleSwitchStatus.BUSY, choice.result)
    }
}
