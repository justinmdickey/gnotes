package com.erisdor.gnotes.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import com.erisdor.gnotes.AppContainer
import kotlinx.coroutines.launch

/**
 * Re-reads the note tree and the tasks when the app comes back from the background (the screen's own first load is not a
 * return), at most once per the container's gate. Without it a list left open overnight stays as it was.
 */
@Composable
fun RefreshOnForeground(container: AppContainer) {
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    DisposableEffect(owner, container) {
        var wasStopped = false
        val o = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_STOP -> wasStopped = true
                Lifecycle.Event.ON_START -> if (wasStopped) {
                    wasStopped = false
                    if (container.foregroundRefresh.tryAcquire()) scope.launch {
                        runCatching { container.tree.refresh() }
                        runCatching { container.tasks.refresh() }
                    }
                }
                else -> {}
            }
        }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
}
