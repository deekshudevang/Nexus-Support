package com.meshlink.app.testing

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/**
 * Installs [testDispatcher] as [Dispatchers.Main], shares its scheduler with [testScope],
 * and clears all tracked [ViewModel] instances before resetting [Dispatchers.Main] so no
 * lingering `viewModelScope` or `WhileSubscribed` coroutines touch Main after teardown.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    val testDispatcher: TestDispatcher = StandardTestDispatcher()
) : TestWatcher() {

    val testScope: TestScope = TestScope(testDispatcher)
    private var viewModelStore: ViewModelStore = ViewModelStore()
    private var instanceCounter = 0

    override fun starting(description: Description) {
        instanceCounter = 0
        viewModelStore = ViewModelStore()
        Dispatchers.setMain(testDispatcher)
    }

    fun <T : ViewModel> track(viewModelClass: Class<T>, creator: () -> T): T {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <VM : ViewModel> create(modelClass: Class<VM>): VM = creator() as VM
        }
        val key = "${viewModelClass.name}#${instanceCounter++}"
        return ViewModelProvider(viewModelStore, factory)[key, viewModelClass]
    }

    inline fun <reified T : ViewModel> track(noinline creator: () -> T): T =
        track(T::class.java, creator)

    fun clearViewModels() {
        viewModelStore.clear()
    }

    override fun finished(description: Description) {
        try {
            viewModelStore.clear()
            testDispatcher.scheduler.runCurrent()
        } finally {
            Dispatchers.resetMain()
        }
    }
}
