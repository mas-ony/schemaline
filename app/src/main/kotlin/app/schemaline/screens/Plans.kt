package app.schemaline.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.schemaline.LocalApp
import app.schemaline.LocalNav
import app.schemaline.R
import app.schemaline.Route
import app.schemaline.data.Mode
import app.schemaline.data.Run
import app.schemaline.sql.Operator
import app.schemaline.sql.Plan
import app.schemaline.sql.plans
import app.schemaline.sql.short
import app.schemaline.ui.Empty
import app.schemaline.ui.Heading
import app.schemaline.ui.IconAction
import app.schemaline.ui.ItemRow
import app.schemaline.ui.Page
import app.schemaline.ui.Sheet
import app.schemaline.ui.Small
import app.schemaline.ui.Waiting
import app.schemaline.ui.coloured
import app.schemaline.ui.count
import app.schemaline.ui.plain
import app.schemaline.ui.t
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The plans that came with a run. */
@Composable
fun PlanTab(run: Run?, onQuery: (String) -> Unit) {
    if (run != null && run.plans.isNotEmpty()) return Plans(run.plans, onQuery)
    if (run?.going == true && (run.mode == Mode.RUN_WITH_PLAN || run.mode == Mode.PLAN_ONLY)) return Waiting()
    Empty(R.drawable.ic_workflow, t(R.string.no_plan), t(R.string.no_plan_hint))
}

/** A plan from a file. */
@Composable
fun PlanPage(route: Route.Plan) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val found by produceState<Result<List<Plan>>?>(null) { value = withContext(Dispatchers.Default) { runCatching { plans(route.xml) } } }
    Page(route.title, t(R.string.plan)) { bars ->
        Column(Modifier.padding(bars)) {
            val all = found ?: return@Column Waiting()
            all.exceptionOrNull()?.let { return@Column Empty(R.drawable.ic_triangle_alert, t(R.string.not_a_plan), it.message.orEmpty()) }
            if (all.getOrThrow().isEmpty()) Empty(R.drawable.ic_workflow, t(R.string.empty_plan)) else Plans(all.getOrThrow()) { sql -> app.run { nav.open(app.new(app.freeTitle(), sql)) } }
        }
    }
}

@Composable
private fun Plans(plans: List<Plan>, onQuery: (String) -> Unit) = Column(Modifier.fillMaxSize()) {
    val app = LocalApp.current
    var chosen by rememberSaveable { mutableIntStateOf(0) }
    var steps by rememberSaveable { mutableStateOf(false) }
    var open by remember { mutableStateOf<Operator?>(null) }
    val plan = plans[minOf(chosen, plans.size - 1)]
    val all = plans.sumOf { it.cost }.takeIf { it > 0 } ?: 1.0
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) app.run {
            app.write(uri) { it.write(plan.xml.toByteArray()) }
            app.say(R.string.saved)
        }
    }
    if (plans.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp, 4.dp), Arrangement.spacedBy(8.dp)) {
        for ((i, one) in plans.withIndex()) FilterChip(one === plan, { chosen = i }, { Text("${i + 1} · ${(one.cost / all * 100).roundToInt()} %") })
    }
    Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp, 4.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(plan.sql.replace(Regex("\\s+"), " "), maxLines = 2, overflow = TextOverflow.Ellipsis, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            Small(t(R.string.plan_cost, short(plan.cost)))
        }
        IconAction(if (steps) R.drawable.ic_workflow else R.drawable.ic_list_ordered, t(if (steps) R.string.show_diagram else R.string.show_steps)) { steps = !steps }
        IconAction(R.drawable.ic_save, t(R.string.save_plan)) { save.launch("plan.sqlplan") }
    }
    for ((impact, script) in plan.indexes) Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.tertiaryContainer).padding(start = 16.dp, end = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Text(t(R.string.missing_index, impact.roundToInt()), Modifier.weight(1f).padding(vertical = 8.dp), MaterialTheme.colorScheme.onTertiaryContainer, style = MaterialTheme.typography.bodyMedium)
        TextButton({ onQuery(script) }) { Text(t(R.string.show_script)) }
    }
    if (steps) LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
        items(plan.steps.sortedByDescending { it.cost }, { it.id }) { step ->
            ItemRow(step.name, listOf(step.target.replace('\n', ' '), rows(step)).filter(String::isNotEmpty).joinToString(" · "), if (step.warnings.isEmpty()) null else R.drawable.ic_triangle_alert, trailing = { Text(share(step, plan), style = MaterialTheme.typography.titleMedium) }) { open = step }
        }
    } else Diagram(plan, Modifier.weight(1f)) { open = it }

    open?.let { step ->
        Sheet({ open = null }, step.name) {
            for (warning in step.warnings) ItemRow(warning, icon = R.drawable.ic_triangle_alert, color = MaterialTheme.colorScheme.error)
            Fact(t(R.string.plan_share), share(step, plan))
            for ((label, value) in step.facts) if ('\n' in value || value.length > 60) {
                Heading(t(label))
                Text(coloured(value), Modifier.padding(16.dp, 0.dp), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            } else Fact(t(label), value)
        }
    }
}

private fun share(step: Operator, plan: Plan) = "${(step.cost / (plan.cost.takeIf { it > 0 } ?: 1.0) * 100).roundToInt()} %"

@Composable
private fun rows(step: Operator) = step.actualRows?.let { count(R.plurals.rows, it) } ?: t(R.string.rows_expected, short(step.rows))

private val BOX_W = 176.dp
private val BOX_H = 92.dp
private val GAP_X = 14.dp
private val GAP_Y = 34.dp

/** Where a step stands, counted in boxes. */
private class Spot(val step: Operator, val x: Float, val y: Int, val feeders: List<Spot>) {
    fun all(): List<Spot> = listOf(this) + feeders.flatMap { it.all() }
}

/** Puts what feeds a step below it, side by side. Gives the spot and how many boxes wide everything under it is. */
private fun place(step: Operator, left: Float, y: Int): Pair<Spot, Float> {
    var x = left
    val feeders = step.children.map { child -> place(child, x, y + 1).also { x += it.second }.first }
    val at = if (feeders.isEmpty()) left else (feeders.first().x + feeders.last().x) / 2
    return Spot(step, at, y, feeders) to maxOf(1f, x - left)
}

/** The steps as boxes, with the result on top. The lines are as thick as the rows that flow are many. */
@Composable
private fun Diagram(plan: Plan, modifier: Modifier, onOpen: (Operator) -> Unit) = BoxWithConstraints(modifier.fillMaxSize()) {
    val (top, wide) = remember(plan) { place(plan.root, 0f, 0) }
    val spots = remember(top) { top.all() }
    val deep = spots.maxOf { it.y } + 1
    val whole = (BOX_W + GAP_X) * wide + GAP_X
    val tall = (BOX_H + GAP_Y) * deep + 72.dp
    val density = LocalDensity.current
    // The boxes grow with the phone's text size. A wide plan starts so small that the names can just be read.
    val large = density.fontScale
    // Compose cannot measure what is longer than about this many pixels.
    val most = minOf(2 * large, 32_000 / with(density) { maxOf(whole, tall).toPx() })
    val least = minOf(0.35f, most)
    var wanted by rememberSaveable(plan.sql) { mutableFloatStateOf((maxWidth / whole).coerceIn(0.75f * large, large)) }
    val zoom = wanted.coerceIn(least, most)
    val sideways = rememberScrollState()
    val room = with(density) { maxWidth.toPx() }
    LaunchedEffect(plan) { with(density) { ((GAP_X + (BOX_W + GAP_X) * top.x + BOX_W / 2).toPx() * zoom - room / 2) }.let { if (it > 0) sideways.scrollTo(it.toInt()) } }
    val pinch = rememberTransformableState { change, _, _ -> wanted = (wanted * change).coerceIn(least, most) }
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().horizontalScroll(sideways).verticalScroll(rememberScrollState()).transformable(pinch, canPan = { false })) {
        // Everything inside is measured with another density, so that text stays sharp and the page knows its real size.
        CompositionLocalProvider(LocalDensity provides Density(density.density * zoom)) {
            Box(Modifier.size(whole, tall).drawBehind {
                fun DrawLines(spot: Spot) {
                    for (feeder in spot.feeders) {
                        val from = Offset((GAP_X + (BOX_W + GAP_X) * feeder.x + BOX_W / 2).toPx(), ((BOX_H + GAP_Y) * feeder.y).toPx())
                        val to = Offset((GAP_X + (BOX_W + GAP_X) * spot.x + BOX_W / 2).toPx(), ((BOX_H + GAP_Y) * spot.y + BOX_H).toPx())
                        val rows = feeder.step.actualRows?.toDouble() ?: feeder.step.rows
                        val middle = (from.y + to.y) / 2
                        drawPath(Path().apply { moveTo(from.x, from.y); cubicTo(from.x, middle, to.x, middle, to.x, to.y) }, colors.outline, style = Stroke((1 + ln(1 + rows) / 2).toFloat().coerceAtMost(8f).dp.toPx()))
                        DrawLines(feeder)
                    }
                }
                DrawLines(top)
            }) {
                for (spot in spots) Step(spot.step, plan, Modifier.offset(GAP_X + (BOX_W + GAP_X) * spot.x, (BOX_H + GAP_Y) * spot.y).size(BOX_W, BOX_H)) { onOpen(spot.step) }
            }
        }
    }
    Row(Modifier.align(Alignment.BottomEnd).padding(12.dp).background(colors.surfaceContainerHigh, RoundedCornerShape(24.dp))) {
        IconAction(R.drawable.ic_minus, t(R.string.zoom_out)) { wanted = (zoom / 1.25f).coerceAtLeast(least) }
        IconAction(R.drawable.ic_plus, t(R.string.zoom_in)) { wanted = (zoom * 1.25f).coerceAtMost(most) }
    }
}

@Composable
private fun Step(step: Operator, plan: Plan, modifier: Modifier, onClick: () -> Unit) {
    val heavy = plan.cost > 0 && step.cost / plan.cost >= 0.25
    val colors = MaterialTheme.colorScheme
    val ink = if (heavy) colors.onTertiaryContainer else colors.onSurface
    Column(modifier.clip(RoundedCornerShape(10.dp)).background(if (heavy) colors.tertiaryContainer else colors.surfaceContainerHigh).clickable(role = Role.Button, onClick = onClick).padding(10.dp, 6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (step.warnings.isNotEmpty()) Icon(painterResource(R.drawable.ic_triangle_alert), t(R.string.warning), Modifier.size(14.dp), colors.error)
            Text(step.name, Modifier.weight(1f), ink, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
        }
        Text(step.target.replace('\n', ' '), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        Box(Modifier.weight(1f))
        Text(rows(step), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        Text(listOfNotNull(t(R.string.plan_share_short, share(step, plan)), step.milliseconds?.let { "${plain(it)} ms" }).joinToString(" · "), color = ink, maxLines = 1, style = MaterialTheme.typography.labelMedium)
    }
}
