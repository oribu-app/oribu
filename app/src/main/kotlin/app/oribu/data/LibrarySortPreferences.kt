package app.oribu.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.oribu.model.LibrarySort
import app.oribu.model.MediaType
import app.oribu.model.SortChoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

private val Context.librarySortDataStore by preferencesDataStore(name = "library_sort_prefs")

/** The order chosen for each type's list. A type that is missing was never changed. */
object LibrarySortPreferences {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var appContext: Context

    private val _choices = MutableStateFlow<Map<MediaType, SortChoice>>(emptyMap())
    val choices: StateFlow<Map<MediaType, SortChoice>> = _choices

    fun init(context: Context) {
        appContext = context.applicationContext
        scope.launch {
            appContext.librarySortDataStore.data.collect { prefs ->
                _choices.value =
                    MediaType.entries
                        .mapNotNull { type -> SortChoice.fromPref(prefs[key(type)])?.let { type to it } }
                        .toMap()
            }
        }
    }

    fun set(
        type: MediaType,
        sort: LibrarySort,
        descending: Boolean,
    ) {
        val choice = SortChoice(sort, descending)
        _choices.value += type to choice
        scope.launch {
            appContext.librarySortDataStore.edit { prefs -> prefs[key(type)] = choice.prefValue }
        }
    }

    private fun key(type: MediaType) = stringPreferencesKey(type.dbValue)
}
