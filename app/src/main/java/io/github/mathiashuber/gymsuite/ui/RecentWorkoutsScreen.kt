package io.github.mathiashuber.gymsuite.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mathiashuber.gymsuite.data.Workout
import java.time.LocalDate

/**
 * Synced workouts, newest first. Nothing is downloaded until one is picked:
 * then its set timings and heart rate are fetched and the analysis opens.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecentWorkoutsScreen(vm: AppViewModel, onBack: () -> Unit, onOpen: (Long) -> Unit) {
    val store by vm.store.collectAsStateWithLifecycle()
    val eras by vm.eras.collectAsStateWithLifecycle()
    val details by vm.details.collectAsStateWithLifecycle()
    val cached by vm.cachedDetails.collectAsStateWithLifecycle()
    val sync by vm.sync.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var shown by rememberSaveable { mutableIntStateOf(30) }

    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); vm.consumeMessage() } }

    val workouts = remember(store) { store.workouts.sortedByDescending { it.startTimeLocal } }
    val types = remember(eras) { eras?.classified?.associate { it.workout.activityId to it.type }.orEmpty() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Workout analysis") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = { vm.sync(full = false) }, enabled = sync == null) {
                        Icon(Icons.Default.Refresh, "Check for new workouts")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Pick a workout to see every set and rest with its duration and your heart rate. " +
                            "Its data is downloaded from Garmin when you open it and then kept on the phone.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    sync?.let {
                        Text(it.message, style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            }
            items(workouts.take(shown), key = { it.activityId }) { w ->
                WorkoutRow(
                    w,
                    type = types[w.activityId],
                    loading = details[w.activityId] == DetailState.Loading,
                    saved = w.activityId in cached,
                    onClick = { vm.loadDetail(w.activityId) { onOpen(w.activityId) } },
                )
                HorizontalDivider()
            }
            if (workouts.size > shown) {
                item {
                    OutlinedButton(onClick = { shown += 30 }, Modifier.fillMaxWidth().padding(16.dp)) {
                        Text("Show older workouts")
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkoutRow(
    w: Workout,
    type: io.github.mathiashuber.gymsuite.analysis.SessionType?,
    loading: Boolean,
    saved: Boolean,
    onClick: () -> Unit,
) {
    val date = runCatching { LocalDate.parse(w.date).format(dayFormat) }.getOrDefault(w.date)
    Row(
        Modifier.fillMaxWidth().clickable(enabled = !loading, onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(date + "  " + w.startTimeLocal.drop(11).take(5), style = MaterialTheme.typography.bodyLarge)
            Text(
                w.name.replace("​", "") + " · ${w.sets.size} sets" + (w.durationSec?.let { " · ${fmtClock(it)}" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(8.dp))
        when {
            loading -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            else -> Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                type?.let { TypeChip(it) }
                if (saved) Text("on phone", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
