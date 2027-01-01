package app.hyprtrack

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.provider.MediaStore
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import java.io.File
import java.time.LocalDate

@Composable fun WrappedLink(open: ()->Unit) {
    val context = LocalContext.current
    val art = remember(context) { StoryArt(context) }
    Surface(onClick=open,shape=RoundedCornerShape(22.dp),color=Color(orange),modifier=Modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val recordWidth = if (maxWidth < 290.dp) 68.dp else 96.dp
            Row(Modifier.padding(start=16.dp,end=8.dp),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical=16.dp)) {
                    Title("HyprTrack Wrapped",22,Color(plum))
                    Gap(4)
                    Note("Explore your year so far",color=Color(plum))
                }
                Canvas(Modifier.size(recordWidth,110.dp)) {
                    art.record(drawContext.canvas.nativeCanvas,size.width*.62f,size.height*.53f,size.width*.53f)
                }
            }
        }
    }
}

internal suspend fun saveImage(context: Context, image:Bitmap, year:Int) = withContext(Dispatchers.IO) {
    val resolver=context.contentResolver
    val values=ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME,"HyprTrack Wrapped $year.png")
        put(MediaStore.Images.Media.MIME_TYPE,"image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/HyprTrack")
        put(MediaStore.Images.Media.IS_PENDING,1)
    }
    val uri=checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values))
    try {
        checkNotNull(resolver.openOutputStream(uri)).use { check(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
        // PNG compression is blocking. A closed or replaced preview must
        // discard its pending row instead of publishing it on completion.
        ensureActive()
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING,0)
        check(resolver.update(uri,values,null,null)==1)
        uri
    } catch (e:Exception) {
        resolver.delete(uri,null,null)
        throw e
    }
}

internal suspend fun snapshotIntent(context:Context, image:Bitmap): Intent {
    val uri=withContext(Dispatchers.IO) {
        val folder=File(context.cacheDir,"wrapped").apply { mkdirs() }
        val file=File(folder,"HyprTrack-${java.util.UUID.randomUUID()}.png")
        try {
            file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
            ensureActive()
            FileProvider.getUriForFile(context,"${context.packageName}.snapshot",file)
        } catch (e:Exception) {
            file.delete()
            throw e
        }
    }
    return Intent(Intent.ACTION_SEND).apply {
        type="image/png"
        putExtra(Intent.EXTRA_STREAM,uri)
        clipData=ClipData.newUri(context.contentResolver,"Wrapped",uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

@Composable private fun reduceWrappedMotion(): Boolean {
    prefVersion()
    return LocalContext.current.tracker.prefs.getBoolean("reduceMotion",false) ||
        !ValueAnimator.areAnimatorsEnabled()
}

@Composable fun WrappedLoading(year: Int) {
    val context = LocalContext.current
    val art = remember(context) { StoryArt(context) }
    val reduced = reduceWrappedMotion()
    val loading = remember { Animatable(0f) }
    val message = "Adding up your year…"
    LaunchedEffect(reduced) {
        if (!reduced) loading.animateTo(1f,infiniteRepeatable(tween(2200,easing=LinearEasing)))
    }
    Canvas(Modifier.fillMaxSize().background(Color(orange)).semantics { contentDescription=message }) {
        art.chapter(drawContext.canvas.nativeCanvas,size.width,size.height,Chapter.COVER,null,year,
            message,if (reduced) 1f else .22f + .78f*loading.value)
    }
}

// Only the content inside the insets changes palette. HyprTheme still owns
// the status and navigation bars and their matching icon contrast.
@Composable internal fun WrappedSurface(content: @Composable ColumnScope.() -> Unit) {
    val bars = base
    val colors = remember {
        darkColorScheme(
            background = Color(plum), surfaceContainerHigh = Color(plum),
            // DeviceTabs uses surface for the selected tab, including the
            // desktop chooser when more than one peer is online.
            surface = Color(0xff7954c0), primary = Color(cream),
            onSurface = Color(cream), onSurfaceVariant = Color(0xffe4def5)
        )
    }
    MaterialTheme(colorScheme = colors) {
        Column(Modifier.fillMaxSize().background(bars).safeDrawingPadding().background(base),content=content)
    }
}

internal data class PosterOptions(
    val light: Boolean = false, val landscape: Boolean = false, val hideApps: Boolean = false
) {
    companion object {
        val saver = listSaver<PosterOptions,Boolean>(
            save = { listOf(it.light,it.landscape,it.hideApps) },
            restore = { PosterOptions(it[0],it[1],it[2]) }
        )
    }
}

@Composable fun WrappedPage(s: State, close: () -> Unit) {
    val app = LocalContext.current.tracker
    val version = prefVersion()
    if (!wrappedAvailable(s,app.prefs.getBoolean("wrappedPreview",false))) {
        LaunchedEffect(Unit) { close() }
        return
    }
    var year by rememberSaveable { mutableIntStateOf(s.today.year) }
    var years by remember(s.today.year) { mutableStateOf(listOf(s.today.year)) }
    LaunchedEffect(s.today.year) {
        try {
            years = (listOf(s.today.year,year) + app.years()).distinct().sortedDescending()
        } catch (e: CancellationException) { throw e }
          catch (_: Exception) { years = listOf(year) }
    }
    // Retain the privacy choice across source and year changes, never the
    // report, an expanded dialog or the bitmap itself.
    val poster = rememberSaveable(stateSaver=PosterOptions.saver) { mutableStateOf(PosterOptions()) }
    WrappedSurface {
        DeviceYear(s,year) { effective,report,remote ->
            val overlap = LocalOverlap.current.takeIf { remote }
            val series = LocalCombinedSeries.current.takeIf { overlap != null }
            val through = minOf(effective.today, LocalDate.of(year,12,31))
            val story = remember(report,year,effective.labels,effective.focusEnabled,version,remote,overlap,series,through) {
                val classes = buildMap {
                    for ((id,_) in report.apps) {
                        app.prefs.getString("class:$id",null)?.let { put(id,it) }
                    }
                }
                YearStory(report,year,effective.labels,effective.focusEnabled,classes,overlap,remote,series,through)
            }
            // Changing device or losing the connection disposes every chart and
            // bitmap. Only control state is saveable, never the annual report.
            key(year,remote,overlap != null,effective.focusEnabled) {
                StoryPlayer(story,years,{ year=it },close,poster)
            }
        }
    }
}

@Composable internal fun StoryPlayer(
    story: YearStory, years: List<Int>, choose: (Int) -> Unit, close: () -> Unit,
    poster: MutableState<PosterOptions>, reduced: Boolean = reduceWrappedMotion(),
    render: suspend (Context, YearStory, PosterOptions) -> Bitmap = ::renderPoster,
    export: suspend (Context, Bitmap, Int, Boolean) -> Unit = ::exportPoster
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val art = remember(context) { StoryArt(context) }
    val chapters = story.chapters
    val reader = context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
    var paused by rememberSaveable { mutableStateOf(reduced || reader) }
    var selected by rememberSaveable { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    val hideApps = poster.value.hideApps
    val index = selected.coerceIn(chapters.indices)
    val chapter = chapters[index]
    val fg = Color(chapter.ink)
    val last = chapter == Chapter.POSTER
    val playable = chapters.size > 1 && !last
    val clock = remember(index,chapter) { Animatable(0f) }
    var showComplete by remember(index,chapter) { mutableStateOf(paused || reduced) }
    var selection by remember(index,chapter) { mutableStateOf<Int?>(null) }
    var reading by remember(index,chapter) { mutableStateOf(false) }
    val description = remember(chapter,story,selection,hideApps) {
        story.describe(chapter,selection,hideApps)
    }
    fun go(position:Int) { selected=position.coerceIn(chapters.indices) }
    fun playPause() {
        paused = !paused
        if (paused) showComplete = true
    }
    fun inspect(bar:Int) {
        selection = bar
        paused = true
        showComplete = true
    }
    BackHandler(index>0) { go(index-1) }
    LaunchedEffect(clock,paused,menu,reading,reduced,playable,lifecycle) {
        if (paused || menu || reading || reduced || !playable) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val length = when (chapter) {
                Chapter.TICKET, Chapter.APPS, Chapter.DEVICES, Chapter.MIX -> 8500
                Chapter.MONTHS, Chapter.CLOCK -> 9300
                else -> 6500
            }
            clock.animateTo(1f,tween(((1-clock.value)*length).toInt(),easing=LinearEasing))
            if (selected==index && !paused && !menu && !reading) go(index+1)
        }
    }
    // The poster has no outgoing chapter on top of it. Switch its whole
    // background on the same frame as the empty print, even with motion on.
    val paper = if (last || reduced) Color(chapter.paper)
        else animateColorAsState(Color(chapter.paper),tween(240),label="Story paper").value
    val fontScale = LocalDensity.current.fontScale
    if (reading) AlertDialog(
        onDismissRequest={reading=false},
        title={Title("Wrapped ${story.year}",20)},
        text={Text(description,Modifier.verticalScroll(rememberScrollState()),style=MaterialTheme.typography.bodyLarge)},
        confirmButton={TextButton(onClick={reading=false}) { Text("Done") }}
    )
    BoxWithConstraints(Modifier.fillMaxSize().background(paper),contentAlignment=Alignment.Center) {
        val compact = maxHeight < 320.dp && maxWidth >= 210.dp + 150.dp*fontScale && fontScale <= 1.35f && playable
        val narrow = maxWidth < 315.dp || fontScale > 1.25f
        val showReader = !last && (narrow || maxHeight < 380.dp)
        Column(Modifier.widthIn(max=1060.dp).fillMaxSize()) {
            if (chapters.size > 1) Canvas(Modifier.fillMaxWidth().padding(start=12.dp,end=12.dp,top=7.dp)
                .height(4.dp).semantics { contentDescription = "Story ${index+1} of ${chapters.size}" }) {
                val gap=4.dp.toPx()
                val step=(size.width+gap)/chapters.size
                for (i in chapters.indices) {
                    val fill=when { i<index || (i==index && last) -> 1f; i>index -> 0f; else -> clock.value.coerceAtLeast(.04f) }
                    val start=Offset(i*step,0f)
                    drawRoundRect(fg.copy(alpha=.22f),start,Size(step-gap,size.height),CornerRadius(size.height))
                    if(fill>0) drawRoundRect(fg,start,Size((step-gap)*fill,size.height),CornerRadius(size.height))
                }
            }
            val controls: @Composable RowScope.() -> Unit = {
                IconButton(onClick={go(index-1)},enabled=index>0,modifier=Modifier.background(fg.copy(alpha=.1f),CircleShape)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack,"Previous story",tint=if(index>0) fg else fg.copy(alpha=.33f))
                }
                if (!reduced) TextButton(onClick={playPause()},contentPadding=PaddingValues(horizontal=4.dp),
                    modifier=Modifier.weight(1f)) {
                    Text(if(paused) "Play" else "Pause",color=fg,fontSize=16.sp)
                } else Box(Modifier.weight(1f),contentAlignment=Alignment.Center) {
                    Text("${index+1} / ${chapters.size}",color=fg,fontSize=14.sp)
                }
                Button(onClick={go(index+1)},colors=ButtonDefaults.buttonColors(containerColor=fg,contentColor=paper),
                    contentPadding=PaddingValues(horizontal=if(narrow || compact) 8.dp else 16.dp),
                    modifier=Modifier.widthIn(max=if(compact) 108.dp else 138.dp).heightIn(min=48.dp)) {
                    Text(if(index==chapters.lastIndex-1) "Snapshot" else "Next",fontSize=16.sp)
                    if(!narrow && !compact) {
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.AutoMirrored.Filled.ArrowForward,null,Modifier.size(19.dp))
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(start=if(compact) 4.dp else 12.dp,end=4.dp),
                verticalAlignment=Alignment.CenterVertically) {
                if (!compact && showReader) {
                    TextButton(onClick={reading=true},modifier=Modifier.weight(1f),contentPadding=PaddingValues(4.dp)) {
                        Text("Read",color=fg)
                    }
                } else if (!compact) {
                    Glyph(TODAY,fg)
                    Spacer(Modifier.width(5.dp))
                    if (narrow) Spacer(Modifier.weight(1f))
                    else Text("HyprTrack",Modifier.weight(1f),color=fg,fontFamily=Display,
                        fontWeight=FontWeight.Bold,fontSize=19.sp,letterSpacing=(-.5).sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                Box {
                    if (years.size>1) TextButton(onClick={menu=true},contentPadding=PaddingValues(horizontal=4.dp)) {
                        Text("${story.year} ▾",color=fg)
                    } else Text(story.year.toString(),Modifier.padding(horizontal=6.dp),color=fg,fontFamily=Outfit,fontSize=15.sp)
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                        years.forEach { choice ->
                            DropdownMenuItem(text={Text("$choice")},onClick={menu=false;choose(choice)})
                        }
                    }
                }
                if (playable) IconButton(onClick={go(chapters.lastIndex)}) {
                    Icon(Icons.Default.Share,"Preview snapshot",tint=fg,modifier=Modifier.size(20.dp))
                }
                if (compact) controls()
                IconButton(onClick=close) { Icon(Icons.Default.Close,"Close Wrapped",tint=fg) }
            }
            if (last) {
                PosterPage(story,poster,{go(index-1)},{paused=reduced || reader;go(0)},render,export)
            } else {
                val gestures = if (!playable) Modifier else Modifier
                    .pointerInput(index,chapter) {
                        var stage = StoryStage(size.width.toFloat(),size.height.toFloat())
                        var dx=0f
                        var scrubbing=false
                        detectHorizontalDragGestures(onDragStart={ offset ->
                            dx=0f
                            stage=StoryStage(size.width.toFloat(),size.height.toFloat())
                            val bar=stage.barAt(chapter,offset.x,offset.y)
                            scrubbing=bar!=null
                            if(bar!=null) inspect(bar)
                        },onDragEnd={
                            if (!scrubbing) {
                                if(dx < -42.dp.toPx()) go(index+1)
                                if(dx > 42.dp.toPx()) go(index-1)
                            }
                        }) { change,delta ->
                            change.consume()
                            if(scrubbing) stage.barAt(chapter,change.position.x,change.position.y)?.let(::inspect)
                            else dx+=delta
                        }
                    }.pointerInput(index,chapter,reduced) {
                        detectTapGestures(onLongPress={reading=true}) { offset ->
                            val bar=StoryStage(size.width.toFloat(),size.height.toFloat()).barAt(chapter,offset.x,offset.y)
                            when {
                                bar!=null -> inspect(bar)
                                offset.x<size.width*.28f -> go(index-1)
                                offset.x>size.width*.72f -> go(index+1)
                                !reduced -> playPause()
                            }
                        }
                    }
                Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().then(gestures).semantics {
                    contentDescription=description
                    liveRegion=LiveRegionMode.Polite
                    if (playable) onLongClick("Read story") { reading=true; true }
                    if (chapter.barCount>0) {
                        val current=selection ?: if (chapter==Chapter.CLOCK) story.peakHour else story.peakMonth
                        val label=if (chapter==Chapter.CLOCK) "hour" else "month"
                        customActions=buildList {
                            if(current>0) add(CustomAccessibilityAction("Previous $label") { inspect(current-1);true })
                            if(current<chapter.barCount-1) add(CustomAccessibilityAction("Next $label") { inspect(current+1);true })
                        }
                    }
                }) {
                    key(story) {
                        AnimatedContent(chapter,modifier=Modifier.fillMaxSize(),label="Chapter",transitionSpec={
                            val direction=if(targetState.ordinal>initialState.ordinal) 1 else -1
                            if (reduced) EnterTransition.None togetherWith ExitTransition.None
                            else {
                                val entrance = when(targetState) {
                                    Chapter.AWARD,Chapter.STREAK,Chapter.MIX -> scaleIn(tween(310),initialScale=.82f)
                                    Chapter.TICKET,Chapter.PICKUPS -> slideInVertically(tween(280)) { it/4 }
                                    else -> slideInHorizontally(tween(280)) { it*direction/3 }
                                }
                                (entrance+fadeIn(tween(220))) togetherWith
                                    (slideOutHorizontally(tween(210)) { -it*direction/3 }+fadeOut(tween(150)))
                            }
                        }) { scene ->
                            Canvas(Modifier.fillMaxSize()) {
                                val frame = if (!playable || scene!=chapter || showComplete || reduced) 1f else clock.value
                                art.chapter(drawContext.canvas.nativeCanvas,size.width,size.height,scene,story,story.year,
                                    null,frame,selection.takeIf { scene==chapter })
                            }
                        }
                    }
                }
                if (playable && !compact) Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=5.dp),
                    verticalAlignment=Alignment.CenterVertically, content=controls)
            }
        }
    }
}

// Changes can arrive faster than a 6.6 MiB print can be painted. Queue
// only live requests, without running several bitmap allocations in parallel.
private val posterDispatcher = Dispatchers.Default.limitedParallelism(1)

private sealed interface PosterPrint {
    data object Preparing : PosterPrint
    data object Failed : PosterPrint
    class Ready(val bitmap: Bitmap) : PosterPrint
}

private suspend fun renderPoster(context: Context, story: YearStory, options: PosterOptions) =
    withContext(posterDispatcher) {
        StoryArt(context).poster(story,options.light,options.landscape,options.hideApps)
    }

private suspend fun exportPoster(context: Context, image: Bitmap, year: Int, save: Boolean) {
    if (save) {
        saveImage(context,image,year)
        Toast.makeText(context,"Saved to Pictures / HyprTrack",Toast.LENGTH_SHORT).show()
    } else {
        val intent = snapshotIntent(context,image)
        currentCoroutineContext().ensureActive()
        context.launchSafely(Intent.createChooser(intent,"Share Wrapped"))
    }
}

@Composable private fun ColumnScope.PosterPage(
    story: YearStory, options: MutableState<PosterOptions>, back: () -> Unit, replay: () -> Unit,
    render: suspend (Context, YearStory, PosterOptions) -> Bitmap,
    export: suspend (Context, Bitmap, Int, Boolean) -> Unit
) {
    var generation by remember { mutableIntStateOf(0) }
    val style = options.value
    val scroll = rememberScrollState()
    // The renderer, any pending export, its bitmap and its buttons must all
    // leave the composition together. Keep only the scroll position across edits.
    key(story, style, generation) {
        PosterRequest(story, style, scroll, back, replay, render, export) { update ->
            if (update != null) options.value = options.value.update()
            generation++
        }
    }
}

@Composable private fun ColumnScope.PosterRequest(
    story: YearStory, style: PosterOptions, scroll: ScrollState,
    back: () -> Unit, replay: () -> Unit,
    render: suspend (Context, YearStory, PosterOptions) -> Bitmap,
    export: suspend (Context, Bitmap, Int, Boolean) -> Unit,
    replace: ((PosterOptions.() -> PosterOptions)?) -> Unit
) {
    val ctx = LocalContext.current
    val (light,landscape,hideApps) = style
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    val print = remember { mutableStateOf<PosterPrint>(PosterPrint.Preparing) }
    LaunchedEffect(Unit) {
        val rendered = try { PosterPrint.Ready(render(ctx,story,style)) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { PosterPrint.Failed }
        ensureActive()
        print.value = rendered
    }
    val result = print.value
    val image = (result as? PosterPrint.Ready)?.bitmap
    val failed = result === PosterPrint.Failed
    val fg = Color(cream)
    val description = remember(story,hideApps) { story.describe(Chapter.POSTER,hideApps=hideApps) }
    fun change(update: PosterOptions.() -> PosterOptions) {
        if (busy || !scope.isActive) return
        // Cancel a stale tap immediately, before the next composition.
        print.value = PosterPrint.Preparing
        replace(update)
    }
    fun output(save: Boolean) {
        // A second tap can arrive before Compose has disabled the buttons.
        if (image == null || print.value !== result || busy || !scope.isActive) return
        busy = true
        scope.launch {
            try { export(ctx,image,story.year,save) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { Toast.makeText(ctx,"Couldn't export your snapshot.",Toast.LENGTH_LONG).show() }
            finally { busy = false }
        }
    }
    if (expanded && image != null) Dialog(onDismissRequest={expanded=false},
        properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Box(Modifier.fillMaxSize().background(Color(plum)).safeDrawingPadding()) {
            Image(image.asImageBitmap(),description,Modifier.fillMaxSize().clickable(onClickLabel="Shrink snapshot") { expanded=false })
            IconButton(onClick={expanded=false},modifier=Modifier.align(Alignment.TopEnd).background(Color(plum),CircleShape)) {
                Icon(Icons.Default.Close,"Close snapshot",tint=fg)
            }
        }
    }
    val ratio = POSTER_LONG_SIDE.toFloat() / POSTER_SHORT_SIDE
    val preview: @Composable (Modifier) -> Unit = { modifier ->
        val printColor = Color(if (light) cream else plum)
        val ink = Color(if (light) plum else cream)
        val enlarge = if (image == null) Modifier else Modifier.clickable(onClickLabel="Enlarge snapshot") {
            if (print.value === result && scope.isActive) expanded = true
        }
        Column(modifier.padding(horizontal=10.dp,vertical=4.dp).then(enlarge),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
            Box(Modifier.weight(1f,fill=false).aspectRatio(if (landscape) ratio else 1f/ratio)
                .testTag("wrapped-print").background(printColor),contentAlignment=Alignment.Center) {
                if (image != null) Image(image.asImageBitmap(),description,Modifier.fillMaxSize())
                else {
                    Box(Modifier.fillMaxSize().border(1.dp,ink.copy(alpha=.36f)),contentAlignment=Alignment.Center) {
                        if (failed) TextButton(onClick={
                            if (print.value === PosterPrint.Failed && scope.isActive) {
                                print.value = PosterPrint.Preparing
                                replace(null)
                            }
                        }) { Text("Retry preview",color=ink) }
                        else {
                            // Static, non-personal artwork also works with motion disabled.
                            val art = remember(ctx) { StoryArt(ctx) }
                            Canvas(Modifier.fillMaxSize()) {
                                art.record(drawContext.canvas.nativeCanvas,center.x,center.y,size.minDimension*.16f)
                            }
                        }
                    }
                }
            }
            Text(when {
                image != null -> "Tap to enlarge"
                failed -> "Preview unavailable"
                else -> "Preparing snapshot…"
            },Modifier.padding(top=4.dp).semantics { liveRegion=LiveRegionMode.Polite },
                color=fg,style=MaterialTheme.typography.bodyMedium)
        }
    }
    val actions: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                IconButton(onClick=back) { Icon(Icons.AutoMirrored.Filled.ArrowBack,"Previous story",tint=fg) }
                TextButton(onClick=replay,modifier=Modifier.weight(1f),contentPadding=PaddingValues(4.dp)) {
                    Text("Replay",color=fg)
                }
                TextButton(onClick={change { copy(light=!this.light) }},enabled=!busy,
                    modifier=Modifier.weight(1.15f),contentPadding=PaddingValues(4.dp)) {
                    Text(if(light) "Use dark" else "Use light")
                }
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick={change { copy(landscape=!this.landscape) }},enabled=!busy,
                    modifier=Modifier.weight(1f),contentPadding=PaddingValues(4.dp)) {
                    Text(if(landscape) "Portrait" else "Landscape")
                }
                if (story.apps.isNotEmpty()) TextButton(onClick={change { copy(hideApps=!this.hideApps) }},enabled=!busy,
                    modifier=Modifier.weight(1.3f),contentPadding=PaddingValues(4.dp)) {
                    Text(if(hideApps) "Show app names" else "Hide app names")
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Button(onClick={output(true)},enabled=image!=null && !busy,
                    modifier=Modifier.weight(1f).heightIn(min=48.dp),contentPadding=PaddingValues(6.dp),
                    colors=ButtonDefaults.buttonColors(containerColor=Color(cream),contentColor=Color(plum),
                        disabledContainerColor=Color(0xff373341),disabledContentColor=Color(0xffc5bfd0))) {
                    Text("Save PNG")
                }
                Button(onClick={output(false)},enabled=image!=null && !busy,
                    modifier=Modifier.weight(1f).heightIn(min=48.dp),contentPadding=PaddingValues(6.dp),
                    colors=ButtonDefaults.buttonColors(containerColor=Color(orange),contentColor=Color(plum),
                        disabledContainerColor=Color(0xff373341),disabledContentColor=Color(0xffc5bfd0))) {
                    Text("Share")
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center) {
        if (maxWidth > maxHeight && maxWidth >= 380.dp && maxHeight >= 136.dp) {
            val actionWidth=(maxWidth*.45f).coerceIn(235.dp,345.dp)
            Row(Modifier.fillMaxSize(),verticalAlignment=Alignment.CenterVertically) {
                preview(Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.width(actionWidth)
                    .verticalScroll(scroll)) { actions() }
            }
        } else {
            val previewHeight=(maxHeight-152.dp).coerceAtLeast(136.dp)
            Column(Modifier.widthIn(max=550.dp).fillMaxWidth().verticalScroll(scroll)) {
                preview(Modifier.fillMaxWidth().height(previewHeight))
                actions()
            }
        }
    }
}
