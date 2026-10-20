package com.serverbox.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel

/** Tiny state-based navigation: setup wizard, one screen, one detail. No navigation library. */
@Composable
fun AppRoot(vm: AppViewModel = viewModel()) {
    var setupDone by rememberSaveable { mutableStateOf(vm.setupDone) }
    val setupSkipped by vm.setupSkipped.collectAsStateWithLifecycle()
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    var filesId by rememberSaveable { mutableStateOf<String?>(null) }
    var settingsId by rememberSaveable { mutableStateOf<String?>(null) }
    var modsId by rememberSaveable { mutableStateOf<String?>(null) }
    // Keeps the settings form (including unsaved edits) when opening the file manager.
    val screenStates = rememberSaveableStateHolder()

    if (!setupDone && !setupSkipped) {
        SetupWizard(vm = vm, onFinished = { setupDone = true })
        return
    }

    // Hardware/gesture back navigates within the app instead of leaving it.
    BackHandler(enabled = filesId != null || settingsId != null || detailId != null || modsId != null) {
        when {
            filesId != null -> filesId = null
            modsId != null -> modsId = null
            settingsId != null -> {
                settingsId?.let { screenStates.removeState("settings-$it") }
                settingsId = null
            }
            else -> detailId = null
        }
    }

    val filesFor = filesId
    if (filesFor != null) {
        screenStates.SaveableStateProvider("files-$filesFor") {
            FileManagerScreen(vm = vm, serverId = filesFor, onBack = { filesId = null })
        }
        return
    }

    val modsFor = modsId
    if (modsFor != null) {
        screenStates.SaveableStateProvider("mods-$modsFor") {
            AddonsScreen(vm = vm, serverId = modsFor, onBack = { modsId = null })
        }
        return
    }

    val settingsFor = settingsId
    if (settingsFor != null) {
        screenStates.SaveableStateProvider("settings-$settingsFor") {
            ServerSettingsScreen(
                vm = vm,
                id = settingsFor,
                onBack = {
                    screenStates.removeState("settings-$settingsFor")
                    settingsId = null
                },
                onOpenFiles = { filesId = it },
                onOpenMods = { modsId = it },
            )
        }
        return
    }

    val id = detailId
    if (id == null) {
        screenStates.SaveableStateProvider("list") {
            ServerListScreen(
                vm = vm,
                onOpen = { detailId = it },
                onOpenFiles = { filesId = it },
                onOpenSettings = { settingsId = it },
            )
        }
    } else {
        screenStates.SaveableStateProvider("detail-$id") {
            ServerDetailScreen(
                vm = vm,
                id = id,
                onBack = { detailId = null },
                onOpenFiles = { filesId = it },
                onOpenSettings = { settingsId = it },
                onOpenMods = { modsId = it },
            )
        }
    }
}
