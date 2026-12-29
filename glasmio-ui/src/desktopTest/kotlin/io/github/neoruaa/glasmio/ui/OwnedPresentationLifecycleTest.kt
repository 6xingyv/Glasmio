/* SPDX-License-Identifier: Apache-2.0 */
package io.github.neoruaa.glasmio.ui

import java.awt.EventQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OwnedPresentationLifecycleTest {
    @Test fun dismissCanNeverMutateTheActiveComposeOrAwtCallbackInline() {
        val work = ArrayDeque<() -> Unit>()
        val lifecycle = OwnedPresentationLifecycle(work::addLast)
        var count = 0
        lifecycle.requestDismiss {
            count++
            lifecycle.requestDismiss { count++ }  // dismissal is still running
        }
        lifecycle.requestDismiss { count++ }
        assertEquals(0, count)
        assertEquals(1, work.size)
        work.removeFirst()()
        assertEquals(1, count)
        assertTrue(work.isEmpty())
        assertTrue(lifecycle.acceptsEvents)
        lifecycle.requestDismiss { count++ }
        work.removeFirst()()
        assertEquals(2, count)
    }

    @Test fun ownerAndComposeCloseStopEventsImmediatelyAndDisposeExactlyOnce() {
        val work = ArrayDeque<() -> Unit>()
        val lifecycle = OwnedPresentationLifecycle(work::addLast)
        val trace = mutableListOf<String>()
        lifecycle.requestDismiss { trace += "stale dismiss" }
        lifecycle.requestClose {
            trace += "unbind"
            lifecycle.requestClose { trace += "duplicate cleanup" }
            trace += "dispose"
        }
        lifecycle.requestClose { trace += "duplicate cleanup" }
        lifecycle.requestDismiss { trace += "late dismiss" }
        assertFalse(lifecycle.acceptsEvents)
        assertEquals(emptyList(), trace)
        assertEquals(2, work.size)
        while (work.isNotEmpty()) work.removeFirst()()
        lifecycle.requestClose { trace += "duplicate cleanup" }
        assertTrue(work.isEmpty())
        assertEquals(listOf("unbind", "dispose"), trace)
    }

    @Test fun dismissWhichUncomposesTheChildQueuesCleanupOnItsOwnTurn() {
        val work = ArrayDeque<() -> Unit>()
        val lifecycle = OwnedPresentationLifecycle(work::addLast)
        val trace = mutableListOf<String>()
        lifecycle.requestDismiss {
            trace += "dismiss begin"
            lifecycle.requestClose { trace += "unbind and dispose" }
            trace += "dismiss end"
        }
        work.removeFirst()()
        assertEquals(listOf("dismiss begin", "dismiss end"), trace)
        work.removeFirst()()
        assertEquals(listOf("dismiss begin", "dismiss end", "unbind and dispose"), trace)
    }

    @Test fun actualEdtDefersTheProductionGateBeyondItsCurrentCallback() {
        var disposed = false
        val lifecycle = OwnedPresentationLifecycle { action -> EventQueue.invokeLater { action() } }
        EventQueue.invokeAndWait {
            lifecycle.requestClose { disposed = true }
            assertFalse(disposed)
            assertFalse(lifecycle.acceptsEvents)
        }
        EventQueue.invokeAndWait { assertTrue(disposed) }
    }

    @Test fun anAnchoredPeerRequiresTranslucencyOrAShape() {
        assertFalse(canHostAnchoredOwnedPresentation(transparent = false, canSetShape = false))
        assertTrue(canHostAnchoredOwnedPresentation(transparent = true, canSetShape = false))
        assertTrue(canHostAnchoredOwnedPresentation(transparent = false, canSetShape = true))
    }
}
