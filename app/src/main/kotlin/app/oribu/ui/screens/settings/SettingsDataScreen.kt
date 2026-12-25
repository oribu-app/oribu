package app.oribu.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.oribu.R
import app.oribu.data.db.DB
import app.oribu.service.MediaCacheService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsDataViewModel : ViewModel() {
    var updatingCache by mutableStateOf(false)
    var updateDone by mutableStateOf(false)
    var updateProgress by mutableStateOf(0 to 0)
    var updateFailures by mutableIntStateOf(0)

    fun updateAllCache() {
        if (updatingCache) return
        viewModelScope.launch {
            updatingCache = true
            updateDone = false
            updateProgress = 0 to 0
            updateFailures = MediaCacheService.updateAll(everything = true) { done, total -> updateProgress = done to total }
            updatingCache = false
            updateDone = true
        }
    }

    fun clearAllData(onDone: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            DB.repo.clearAll()
            DB.cache.deleteAll()
            withContext(Dispatchers.Main) { onDone() }
        }
    }
}

@Composable
fun SettingsDataScreen(
    navController: NavController,
    vm: SettingsDataViewModel = viewModel(),
) {
    var showDeleteDialog by remember { mutableStateOf(false) }

    SettingsScaffold(stringResource(R.string.settings_data_title), navController) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            SettingsClickRow(
                title = stringResource(R.string.settings_data_update_all),
                subtitle =
                    when {
                        vm.updatingCache && vm.updateProgress.second > 0 -> {
                            stringResource(R.string.settings_data_updating_progress, vm.updateProgress.first, vm.updateProgress.second)
                        }

                        vm.updatingCache -> {
                            stringResource(R.string.settings_data_updating)
                        }

                        vm.updateDone && vm.updateFailures > 0 -> {
                            pluralStringResource(R.plurals.settings_data_update_failures, vm.updateFailures, vm.updateFailures)
                        }

                        vm.updateDone -> {
                            stringResource(R.string.settings_data_update_success)
                        }

                        else -> {
                            stringResource(R.string.settings_data_sync_subtitle)
                        }
                    },
                onClick = { vm.updateAllCache() },
                trailing = {
                    if (vm.updatingCache) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = { vm.updateAllCache() }, enabled = !vm.updatingCache) {
                            Icon(Icons.Default.Sync, null)
                        }
                    }
                },
            )

            // A restore wipes the details cache, so refetch it right away.
            BackupSection(onLibraryRestored = { vm.updateAllCache() })

            SettingsClickRow(
                title = stringResource(R.string.settings_data_delete_all),
                subtitle = stringResource(R.string.settings_data_delete_all_subtitle),
                onClick = { showDeleteDialog = true },
                titleColor = MaterialTheme.colorScheme.error,
                trailing = { Icon(Icons.Default.DeleteForever, null, tint = MaterialTheme.colorScheme.error) },
            )
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            icon = { Icon(Icons.Default.DeleteForever, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(stringResource(R.string.settings_data_delete_confirm_title)) },
            text = {
                Text(stringResource(R.string.settings_data_delete_confirm_message))
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteDialog = false
                        vm.clearAllData { navController.popBackStack() }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.settings_data_delete_confirm_button)) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}
