/* SPDX-License-Identifier: Apache-2.0 */
package io.github.neoruaa.glasmio.ui

/**
 * Confined to the EDT; [post] must defer the work to a later EDT turn. Setting the
 * close state synchronously prevents already-posted focus/input/layout work
 * from touching the peer while native cleanup is still pending.
 */
internal class OwnedPresentationLifecycle(private val post: (() -> Unit) -> Unit) {
    private enum class State { Open, Closing, Closed }

    private var state = State.Open
    private var dismissPending = false

    val acceptsEvents: Boolean get() = state == State.Open

    fun requestDismiss(dismiss: () -> Unit) {
        if (!acceptsEvents || dismissPending) return
        dismissPending = true
        post {
            try {
                if (acceptsEvents) dismiss()
            } finally {
                dismissPending = false
            }
        }
    }

    fun requestClose(unbindAndDispose: () -> Unit) {
        if (!acceptsEvents) return
        state = State.Closing
        post {
            state = State.Closed
            unbindAndDispose()
        }
    }
}

internal fun canHostAnchoredOwnedPresentation(transparent: Boolean, canSetShape: Boolean): Boolean =
    transparent || canSetShape
