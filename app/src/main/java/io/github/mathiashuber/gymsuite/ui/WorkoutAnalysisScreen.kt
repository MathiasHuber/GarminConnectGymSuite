package io.github.mathiashuber.gymsuite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mathiashuber.gymsuite.analysis.TimedBlock
import io.github.mathiashuber.gymsuite.analysis.WorkoutDetail
import io.github.mathiashuber.gymsuite.analysis.WorkoutTimeline
import io.github.mathiashuber.gymsuite.data.WeightUnit
import io.github.mathiashuber.gymsuite.data.exerciseDisplayName
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkoutAnalysisScreen(vm: AppViewModel, activityId: Long, onBack: () -> Unit) {
    val details by vm.details.collectAsStateWithLifecycle()
    val store by vm.store.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val state = details[activityId]
    val workout = remember(store, activityId) { store.workouts.firstOrNull { it.activityId == activityId } }

    // Opened directly (e.g. from an exercise's session list): load it here.
    LaunchedEffect(activityId) { if (state == null) vm.loadDetail(activityId) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(workout?.name?.replace("​", "") ?: "Workout", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = { vm.loadDetail(activityId, refresh = true) }, enabled = state != DetailState.Loading) {
                        Icon(Icons.Default.Refresh, "Download again")
                    }
                },
            )
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (state) {
                is DetailState.Ready -> Analysis(state.detail, settings.unit)
                is DetailState.Failed -> Column(
                    Modifier.align(Alignment.Center).padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Couldn't load this workout", style = MaterialTheme.typography.titleMedium)
                    Text(state.message, style = MaterialTheme.typography.bodySmall)
                    Button(onClick = { vm.loadDetail(activityId, refresh = true) }) { Text("Try again") }
                }
                else -> Column(
                    Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator()
                    Text("Downloading set timings and heart rate…", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun Analysis(detail: WorkoutDetail, unit: WeightUnit) {
    val keys = remember(detail) { detail.sets.mapNotNull { it.exerciseKey } }
    val colors = exerciseColors(keys)
    var showWork by rememberSaveable { mutableStateOf(true) }
    var showRest by rememberSaveable { mutableStateOf(true) }
    var selected by remember(detail) { mutableStateOf<Int?>(null) }
    var scrub by remember(detail) { mutableStateOf<Double?>(null) }
    var zoomKey by remember(detail) { mutableStateOf<String?>(null) }

    val total = detail.totalSec.coerceAtLeast(1.0)
    val window = remember(detail, zoomKey) {
        val zoomed = detail.blocks.withIndex().filter { (i, b) ->
            !b.rest && b.exerciseKey == zoomKey || b.rest && detail.blocks.getOrNull(i - 1)?.exerciseKey == zoomKey
        }.map { it.value }
        if (zoomKey == null || zoomed.isEmpty()) 0.0..total
        else (zoomed.minOf { it.startSec } - 20).coerceAtLeast(0.0)..(zoomed.maxOf { it.endSec } + 20).coerceAtMost(total)
    }
    // Consecutive sets of the same exercise form one group in the list.
    val groups = remember(detail) {
        val out = ArrayList<MutableList<IndexedValue<TimedBlock>>>()
        var currentKey: String? = null
        for (iv in detail.blocks.withIndex()) {
            val b = iv.value
            if (!b.rest && (b.exerciseKey != currentKey || out.isEmpty())) {
                out += mutableListOf(iv)
                currentKey = b.exerciseKey
            } else if (out.isNotEmpty()) {
                out.last() += iv
            }
        }
        out
    }

    fun blockAt(t: Double) = detail.blocks.indexOfFirst { t >= it.startSec && t <= it.endSec }.takeIf { it >= 0 }

    LazyColumn(Modifier.fillMaxSize()) {
        item { Summary(detail) }
        item {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Heart rate", style = MaterialTheme.typography.titleSmall)
                    ScrubReadout(detail, scrub, selected, unit)
                    if (detail.hr.isEmpty()) {
                        Text(
                            "No heart rate was recorded for this workout. Set timings are still shown below.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    HrChart(
                        detail = detail,
                        colors = colors,
                        showWork = showWork,
                        showRest = showRest,
                        selectedBlock = selected,
                        window = window,
                        scrubSec = scrub,
                        onScrub = { t ->
                            scrub = t
                            selected = blockAt(t)
                        },
                        modifier = Modifier.fillMaxWidth().height(240.dp),
                    )
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = showWork, onClick = { showWork = !showWork }, label = { Text("Work") })
                        FilterChip(selected = showRest, onClick = { showRest = !showRest }, label = { Text("Rest") })
                        val selKey = selected?.let { detail.blocks.getOrNull(it) }?.exerciseKey
                            ?: selected?.let { detail.blocks.getOrNull(it - 1) }?.exerciseKey
                        if (zoomKey != null) {
                            FilterChip(selected = true, onClick = { zoomKey = null }, label = { Text("Zoom: ${exerciseDisplayName(zoomKey!!)} ✕") })
                        } else if (selKey != null) {
                            FilterChip(selected = false, onClick = { zoomKey = selKey }, label = { Text("Zoom to ${exerciseDisplayName(selKey)}") })
                        }
                    }
                    ExerciseLegend(keys.distinct(), colors)
                }
            }
        }
        item {
            Text(
                "Sets & rests",
                Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
        items(groups, key = { "g" + it.first().index }) { group ->
            val head = group.first().value
            val color = colors[head.exerciseKey] ?: MaterialTheme.colorScheme.outline
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(color))
                    Spacer(Modifier.width(8.dp))
                    Text(head.exerciseKey?.let { exerciseDisplayName(it) } ?: "Set", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Text("${group.count { !it.value.rest }} sets", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                group.forEach { (i, b) ->
                    BlockRow(
                        b, detail, unit, color,
                        selected = i == selected,
                        onClick = {
                            selected = i
                            scrub = (b.startSec + b.endSec) / 2
                        },
                    )
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun Summary(detail: WorkoutDetail) {
    val start = Instant.ofEpochMilli(detail.startEpochMs).atZone(ZoneId.systemDefault())
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            start.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy · HH:mm")),
            style = MaterialTheme.typography.titleMedium,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(fmtClock(detail.totalSec), "duration", Modifier.weight(1f))
            StatTile("${detail.sets.size}", "sets", Modifier.weight(1f))
            StatTile(detail.averageHr?.let { "$it" } ?: "–", "avg bpm", Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(fmtClock(detail.workSec), "under load", Modifier.weight(1f))
            StatTile(fmtClock(detail.restSec), "resting", Modifier.weight(1f))
            StatTile(detail.maxHr?.let { "$it" } ?: "–", "max bpm", Modifier.weight(1f))
        }
        val avgRest = detail.rests.map { it.durationSec }.takeIf { it.isNotEmpty() }?.average()
        if (avgRest != null || detail.calories != null) {
            Text(
                listOfNotNull(
                    avgRest?.let { "Average rest ${fmtClock(it)}" },
                    detail.calories?.let { "${it.toInt()} kcal" },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** What's under the crosshair: time, heart rate and the set or rest it falls in. */
@Composable
private fun ScrubReadout(detail: WorkoutDetail, scrub: Double?, selected: Int?, unit: WeightUnit) {
    val text = if (scrub == null) {
        "Tap or drag on the chart, or tap a set below."
    } else {
        val hr = WorkoutTimeline.hrAt(detail.hr, scrub)?.let { "♥ ${it.bpm} bpm" }
        val block = selected?.let { detail.blocks.getOrNull(it) }
        val where = block?.let { b ->
            if (b.rest) "rest ${fmtClock(scrub - b.startSec)} of ${fmtClock(b.durationSec)}"
            else "set ${b.setNumber} · ${b.exerciseKey?.let { exerciseDisplayName(it) } ?: ""} ${blockLoad(b, unit)}"
        }
        listOfNotNull(fmtClock(scrub), hr, where).joinToString("  ·  ")
    }
    Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
}

private fun blockLoad(b: TimedBlock, unit: WeightUnit): String {
    val reps = b.reps ?: 0
    val w = b.weightKg ?: 0.0
    return when {
        reps > 0 && w > 0 -> "$reps × ${fmtWeight(w, unit)}"
        reps > 0 -> "$reps reps"
        else -> ""
    }
}

@Composable
private fun BlockRow(b: TimedBlock, detail: WorkoutDetail, unit: WeightUnit, color: Color, selected: Boolean, onClick: () -> Unit) {
    val stats = WorkoutTimeline.stats(detail.hr, b.startSec, b.endSec)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        if (b.rest) {
            Row(Modifier.padding(start = 18.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("rest ${fmtClock(b.durationSec)}", style = MaterialTheme.typography.bodySmall, color = muted, modifier = Modifier.weight(1f))
                stats?.let {
                    // Recovery: heart rate at the start and end of the rest.
                    Text("♥ ${it.first} → ${it.last}", style = MaterialTheme.typography.bodySmall, color = muted)
                }
            }
        } else {
            Row(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(3.dp).height(28.dp).background(color))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Set ${b.setNumber}" + blockLoad(b, unit).let { if (it.isEmpty()) "" else "  ·  $it" },
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        "at ${fmtClock(b.startSec)} · ${fmtClock(b.durationSec)} under load",
                        style = MaterialTheme.typography.bodySmall,
                        color = muted,
                    )
                }
                stats?.let {
                    Column(horizontalAlignment = Alignment.End) {
                        Text("♥ ${it.avg}", style = MaterialTheme.typography.titleSmall)
                        Text("max ${it.max}", style = MaterialTheme.typography.labelSmall, color = muted)
                    }
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ExerciseLegend(keys: List<String>, colors: Map<String, Color>) {
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        keys.forEach { k ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(colors[k] ?: MaterialTheme.colorScheme.outline))
                Spacer(Modifier.width(4.dp))
                Text(exerciseDisplayName(k), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f)))
            Spacer(Modifier.width(4.dp))
            Text("Rest", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
